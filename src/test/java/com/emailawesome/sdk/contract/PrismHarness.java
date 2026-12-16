package com.emailawesome.sdk.contract;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.extension.ConditionEvaluationResult;
import org.junit.jupiter.api.extension.ExecutionCondition;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.jupiter.api.extension.ExtensionContext.Namespace;

/**
 * JUnit 5 extension that starts a Prism mock of {@code openapi/public-sdk-v1.yaml} once per JVM, but
 * only when the environment variable {@code PRISM=1}. Otherwise the annotated tests are skipped with
 * a clear message. CI sets PRISM=1.
 *
 * <p>Usage: {@code @ExtendWith(PrismHarness.class)} then {@code PrismHarness.baseUrl()}.
 */
public final class PrismHarness implements ExecutionCondition {

  static final String PRISM_VERSION = "5.16.0";
  private static final Namespace NS = Namespace.create(PrismHarness.class);

  private static volatile String baseUrl;

  /** Base URL of the running Prism mock; only valid inside tests that were not skipped. */
  public static String baseUrl() {
    if (baseUrl == null) {
      throw new IllegalStateException("Prism is not running (set PRISM=1)");
    }
    return baseUrl;
  }

  @Override
  public ConditionEvaluationResult evaluateExecutionCondition(ExtensionContext context) {
    if (!"1".equals(System.getenv("PRISM"))) {
      return ConditionEvaluationResult.disabled(
          "Contract tests skipped: set PRISM=1 to run them against a Prism mock"
              + " (npx @stoplight/prism-cli@" + PRISM_VERSION + ")");
    }
    try {
      context
          .getRoot()
          .getStore(NS)
          .getOrComputeIfAbsent("prism", k -> new PrismProcess(), PrismProcess.class);
    } catch (RuntimeException e) {
      throw new IllegalStateException("Could not start Prism: " + e.getMessage(), e);
    }
    return ConditionEvaluationResult.enabled("Prism mock running at " + baseUrl);
  }

  /** Owns the Prism child process; closed by JUnit when the root context closes. */
  private static final class PrismProcess implements ExtensionContext.Store.CloseableResource {
    private final Process process;

    PrismProcess() {
      try {
        final int port = freePort();
        final Path spec = Paths.get("openapi", "public-sdk-v1.yaml").toAbsolutePath();
        process =
            new ProcessBuilder(
                    "npx", "--yes", "@stoplight/prism-cli@" + PRISM_VERSION,
                    "mock", spec.toString(), "-p", String.valueOf(port), "-h", "127.0.0.1")
                .redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .start();
        waitForPort(port);
        baseUrl = "http://127.0.0.1:" + port;
      } catch (IOException | InterruptedException e) {
        throw new IllegalStateException(e);
      }
    }

    private static int freePort() throws IOException {
      try (ServerSocket s = new ServerSocket(0)) {
        return s.getLocalPort();
      }
    }

    private void waitForPort(int port) throws InterruptedException {
      final long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(120);
      while (System.nanoTime() < deadline) {
        if (!process.isAlive()) {
          throw new IllegalStateException("Prism exited early with code " + process.exitValue());
        }
        try (Socket s = new Socket()) {
          s.connect(new InetSocketAddress("127.0.0.1", port), 500);
          return;
        } catch (IOException notYet) {
          Thread.sleep(250);
        }
      }
      process.destroyForcibly();
      throw new IllegalStateException("Prism did not open port " + port + " within 120 s");
    }

    @Override
    public void close() {
      process.destroy();
    }
  }
}
