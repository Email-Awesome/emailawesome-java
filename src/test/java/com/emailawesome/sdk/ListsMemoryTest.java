package com.emailawesome.sdk;

import static org.assertj.core.api.Assertions.assertThat;

import com.emailawesome.sdk.model.UploadListRequest;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Deterministic proof, run in its own forked JVM (surefire execution
 * "memory-tests", tag "memory") with {@code -Xmx64m}. 64 MB is below the 100 MB payload, so any
 * implementation that buffers a whole file (a byte[] or String of the file) cannot succeed: it
 * throws OutOfMemoryError. A streaming implementation needs only buffers of KBs, the in-test
 * server streams too. After all four variants (Path upload, InputStream upload, Path download,
 * OutputStream download) a full GC must leave retained heap within 20 MB of a post-warm-up baseline,
 * so leaks and caches fail as well. Instantaneous used heap is never asserted (eden garbage).
 * Data is generated on the fly; nothing large is committed.
 */
@Tag("memory")
class ListsMemoryTest {

  private static final long SIZE = 100L * 1024 * 1024;
  private static final long RETAINED_LIMIT = 20L * 1024 * 1024;
  private static final byte[] LINE = "user@example.com,VALID,some-padding-0123456789\n".getBytes(StandardCharsets.UTF_8);

  /** Endless-looking CSV of exactly {@code size} bytes, produced from one small buffer. */
  private static final class GeneratedCsv extends InputStream {
    private long remaining;
    private int pos;

    GeneratedCsv(long size) {
      this.remaining = size;
    }

    @Override
    public int read() {
      if (remaining <= 0) {
        return -1;
      }
      remaining--;
      final int b = LINE[pos];
      pos = (pos + 1) % LINE.length;
      return b;
    }

    @Override
    public int read(byte[] buf, int off, int len) {
      if (remaining <= 0) {
        return -1;
      }
      final int n = (int) Math.min(len, remaining);
      for (int i = 0; i < n; i++) {
        buf[off + i] = LINE[pos];
        pos = (pos + 1) % LINE.length;
      }
      remaining -= n;
      return n;
    }
  }

  @Test
  void theForkedJvmReallyRunsWithTheTightHeapAndExplicitGcEnabled() {
    // Guards the pom argLine at run time: a dropped -Xmx or a -XX:+DisableExplicitGC would make the
    // proof above vacuous without any test failing.
    assertThat(Runtime.getRuntime().maxMemory()).isLessThanOrEqualTo(80L * 1024 * 1024);
    assertThat(java.lang.management.ManagementFactory.getRuntimeMXBean().getInputArguments())
        .noneMatch(a -> a.contains("DisableExplicitGC"));
  }

  private static long settledHeap() {
    for (int i = 0; i < 3; i++) {
      System.gc();
    }
    final Runtime rt = Runtime.getRuntime();
    return rt.totalMemory() - rt.freeMemory();
  }

  @TempDir Path dir;

  @Test
  void uploadAndDownloadOf100MbCompleteInABoundedHeapAndRetainNothing() throws Exception {
    final AtomicLong received = new AtomicLong();
    final HttpServer srv = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
    srv.setExecutor(Executors.newFixedThreadPool(4));
    final String base = "http://127.0.0.1:" + srv.getAddress().getPort();
    srv.createContext(
        "/api/validations/lists_bulk",
        ex -> {
          final byte[] buf = new byte[64 * 1024];
          try (InputStream in = ex.getRequestBody()) {
            int n;
            while ((n = in.read(buf)) > 0) {
              received.addAndGet(n);
            }
          }
          final byte[] body = "{\"id\":\"l-1\",\"status\":\"PENDING\"}".getBytes(StandardCharsets.UTF_8);
          ex.getResponseHeaders().add("Content-Type", "application/json");
          ex.sendResponseHeaders(201, body.length);
          ex.getResponseBody().write(body);
          ex.close();
        });
    srv.createContext(
        "/api/validations/lists/l-1/export",
        ex -> {
          final byte[] body =
              ("{\"id\":\"e-1\",\"download_link\":\"" + base + "/dl\"}").getBytes(StandardCharsets.UTF_8);
          ex.getResponseHeaders().add("Content-Type", "application/json");
          ex.sendResponseHeaders(201, body.length);
          ex.getResponseBody().write(body);
          ex.close();
        });
    srv.createContext(
        "/dl",
        ex -> {
          ex.getResponseHeaders().add("Content-Type", "text/csv");
          ex.sendResponseHeaders(200, SIZE);
          try (InputStream in = new GeneratedCsv(SIZE);
              OutputStream out = ex.getResponseBody()) {
            final byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) {
              out.write(buf, 0, n);
            }
          } catch (IOException ignored) {
            // client went away; the assertions below report it
          }
        });
    srv.start();

    final AtomicLong downloaded = new AtomicLong();
    final OutputStream counting =
        new OutputStream() {
          @Override
          public void write(int b) {
            downloaded.incrementAndGet();
          }

          @Override
          public void write(byte[] b, int off, int len) {
            downloaded.addAndGet(len);
          }
        };

    try (EmailAwesomeClient client =
        EmailAwesomeClient.builder()
            .apiKey("ea_test_key_123")
            .baseUrl(base)
            .timeout(java.time.Duration.ofMinutes(5))
            .build()) {
      // Warm-up with 1 MB so class loading and pools do not count as growth.
      client.lists().upload(UploadListRequest.builder().file(new GeneratedCsv(1024 * 1024), "w.csv").build());
      client.lists().download("l-1", new OutputStream() {
        @Override
        public void write(int b) {}
      }, null);
      received.set(0);
      final long baseline = settledHeap();

      final Path bigIn = dir.resolve("big-in.csv");
      try (InputStream in = new GeneratedCsv(SIZE)) {
        Files.copy(in, bigIn);
      }
      assertThat(Files.size(bigIn)).isEqualTo(SIZE);

      client.lists().upload(UploadListRequest.builder().file(bigIn).build());
      assertThat(received.get()).isGreaterThanOrEqualTo(SIZE);
      Files.delete(bigIn);

      received.set(0);
      client.lists().upload(UploadListRequest.builder().file(new GeneratedCsv(SIZE), "big.csv").build());
      assertThat(received.get()).isGreaterThanOrEqualTo(SIZE);

      final Path out = dir.resolve("big-out.csv");
      client.lists().download("l-1", out, null);
      assertThat(Files.size(out)).isEqualTo(SIZE);
      Files.delete(out);

      client.lists().download("l-1", counting, null);
      assertThat(downloaded.get()).isEqualTo(SIZE);

      assertThat(settledHeap() - baseline).as("retained heap after full GC, bytes").isLessThan(RETAINED_LIMIT);
    } finally {
      srv.stop(0);
      ((java.util.concurrent.ExecutorService) srv.getExecutor()).shutdownNow();
    }
  }
}
