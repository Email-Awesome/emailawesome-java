package com.emailawesome.sdk.ci;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The script scripts/audit-dependencies.sh against a fake {@code curl} (no network). The script must parse
 * coordinates with a classifier, and fail closed on anything it cannot read or look up.
 */
class AuditDependenciesScriptTest {

  private static final Path SCRIPT = Paths.get("scripts", "audit-dependencies.sh").toAbsolutePath();

  @TempDir Path dir;

  @BeforeAll
  static void toolsAvailable() {
    assertThat(has("bash") && has("jq")).as("bash and jq are required to run the audit script tests").isTrue();
  }

  private static boolean has(final String tool) {
    try {
      return new ProcessBuilder("bash", "-c", "command -v " + tool).start().waitFor() == 0;
    } catch (IOException | InterruptedException e) {
      return false;
    }
  }

  private static final class Result {
    final int exit;
    final String output;
    final String requests;

    Result(final int exit, final String output, final String requests) {
      this.exit = exit;
      this.output = output;
      this.requests = requests;
    }
  }

  /** Runs the script; the fake curl appends each -d body to requests.log, then prints {@code response}. */
  private Result run(final String depList, final String response, final int curlExit) throws Exception {
    final Path bin = Files.createDirectories(dir.resolve("bin"));
    final Path log = dir.resolve("requests.log");
    Files.writeString(dir.resolve("response.txt"), response, StandardCharsets.UTF_8);
    final Path curl = bin.resolve("curl");
    Files.writeString(
        curl,
        "#!/usr/bin/env bash\n"
            + "while [ \"$#\" -gt 0 ]; do [ \"$1\" = -d ] && { printf '%s\\n' \"$2\" >> '" + log + "'; }; shift; done\n"
            + "cat '" + dir.resolve("response.txt") + "'\n"
            + "exit " + curlExit + "\n",
        StandardCharsets.UTF_8);
    Files.setPosixFilePermissions(curl, PosixFilePermissions.fromString("rwxr-xr-x"));
    final Path deps = dir.resolve("deps.txt");
    Files.writeString(deps, depList, StandardCharsets.UTF_8);
    final ProcessBuilder pb = new ProcessBuilder(List.of("bash", SCRIPT.toString(), deps.toString()));
    pb.environment().put("PATH", bin + ":" + System.getenv("PATH"));
    pb.redirectErrorStream(true);
    final Process p = pb.start();
    final String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
    assertThat(p.waitFor(30, TimeUnit.SECONDS)).isTrue();
    final String requests =
        Files.exists(log) ? Files.readString(log, StandardCharsets.UTF_8).replaceAll("\\s", "") : "";
    return new Result(p.exitValue(), out, requests);
  }

  private static final String HEADER = "\nThe following files have been resolved:\n";

  @Test
  void auditsAPlainCoordinateWithItsVersion() throws Exception {
    final Result r = run(HEADER + "   com.example:lib:jar:1.2.3:runtime -- module lib (auto)\n", "{}", 0);
    assertThat(r.exit).as(r.output).isZero();
    assertThat(r.requests).contains("com.example:lib").contains("\"version\":\"1.2.3\"");
  }

  @Test
  void auditsAClassifierCoordinateWithTheVersionNotTheClassifier() throws Exception {
    final Result r =
        run(HEADER + "   io.netty:netty-tcnative:jar:linux-x86_64:2.0.61:runtime -- module x (auto)\n", "{}", 0);
    assertThat(r.exit).as(r.output).isZero();
    assertThat(r.requests).contains("io.netty:netty-tcnative").contains("\"version\":\"2.0.61\"");
    assertThat(r.requests).doesNotContain("linux-x86_64\"");
  }

  @Test
  void aLastLineWithoutATrailingNewlineIsStillAudited() throws Exception {
    final Result r = run(HEADER + "   com.example:last:jar:9.9.9:runtime", "{}", 0);
    assertThat(r.exit).as(r.output).isZero();
    assertThat(r.requests).contains("com.example:last").contains("\"version\":\"9.9.9\"");
  }

  @Test
  void aKnownVulnerabilityFails() throws Exception {
    final Result r =
        run(HEADER + "   com.example:lib:jar:1.2.3:runtime\n", "{\"vulns\":[{\"id\":\"GHSA-xxxx\"}]}", 0);
    assertThat(r.exit).isNotZero();
    assertThat(r.output).contains("GHSA-xxxx");
  }

  @Test
  void aFailedLookupFailsClosed() throws Exception {
    assertThat(run(HEADER + "   com.example:lib:jar:1.2.3:runtime\n", "", 22).exit).isNotZero();
  }

  @Test
  void aNonJsonResponseFailsClosed() throws Exception {
    assertThat(run(HEADER + "   com.example:lib:jar:1.2.3:runtime\n", "<html>502</html>", 0).exit)
        .isNotZero();
  }

  @Test
  void aJsonResponseThatIsNotAnObjectFailsClosed() throws Exception {
    assertThat(run(HEADER + "   com.example:lib:jar:1.2.3:runtime\n", "[]", 0).exit).isNotZero();
  }

  @Test
  void anUnparseableDependencyLineFailsClosed() throws Exception {
    final Result r =
        run(HEADER + "   com.example:lib:jar:1.2.3:runtime\n   garbage:line\n", "{}", 0);
    assertThat(r.exit).isNotZero();
    assertThat(r.output).contains("garbage:line");
  }

  @Test
  void anEmptyListIsRefused() throws Exception {
    assertThat(run(HEADER + "   none\n", "{}", 0).exit).isNotZero();
  }
}
