package com.emailawesome.sdk;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The release gate script must refuse to continue unless jar, sources, javadoc and pom exist. */
class ReleaseArtifactsCheckTest {

  private static final String ARTIFACT = "emailawesome-java";
  private static final String VERSION = "0.1.0";
  private static final Path SCRIPT = Paths.get("scripts", "check-release-artifacts.sh").toAbsolutePath();

  @TempDir Path dir;

  @BeforeAll
  static void bashAvailable() throws Exception {
    boolean ok;
    try {
      ok = new ProcessBuilder("bash", "-c", "true").start().waitFor() == 0;
    } catch (IOException e) {
      ok = false;
    }
    assumeTrue(ok, "bash is required");
  }

  private static final class Result {
    final int exit;
    final String output;

    Result(int exit, String output) {
      this.exit = exit;
      this.output = output;
    }
  }

  private void write(String name, String content) throws IOException {
    Files.write(dir.resolve(name), content.getBytes(StandardCharsets.UTF_8));
  }

  private void writeAll() throws IOException {
    write(ARTIFACT + "-" + VERSION + ".jar", "jar");
    write(ARTIFACT + "-" + VERSION + "-sources.jar", "sources");
    write(ARTIFACT + "-" + VERSION + "-javadoc.jar", "javadoc");
    write("pom.xml", "<project/>");
  }

  private Result run(String version) throws Exception {
    final Process p =
        new ProcessBuilder(
                Arrays.asList(
                    "bash",
                    SCRIPT.toString(),
                    dir.toString(),
                    ARTIFACT,
                    version,
                    dir.resolve("pom.xml").toString()))
            .redirectErrorStream(true)
            .start();
    final byte[] out = readAll(p);
    assertThat(p.waitFor(30, TimeUnit.SECONDS)).isTrue();
    return new Result(p.exitValue(), new String(out, StandardCharsets.UTF_8));
  }

  private static byte[] readAll(Process p) throws IOException {
    return p.getInputStream().readAllBytes();
  }

  @Test
  void passesWhenAllFourArtifactsArePresent() throws Exception {
    writeAll();
    final Result r = run(VERSION);
    assertThat(r.exit).as(r.output).isZero();
  }

  @Test
  void failsNamingEachMissingArtifact() throws Exception {
    final String[] names = {
      ARTIFACT + "-" + VERSION + ".jar",
      ARTIFACT + "-" + VERSION + "-sources.jar",
      ARTIFACT + "-" + VERSION + "-javadoc.jar",
      "pom.xml"
    };
    for (final String missing : names) {
      writeAll();
      Files.delete(dir.resolve(missing));
      final Result r = run(VERSION);
      assertThat(r.exit).as("missing " + missing).isNotZero();
      assertThat(r.output).contains(missing);
    }
  }

  @Test
  void failsOnAnEmptyArtifact() throws Exception {
    writeAll();
    write(ARTIFACT + "-" + VERSION + "-javadoc.jar", "");
    final Result r = run(VERSION);
    assertThat(r.exit).isNotZero();
    assertThat(r.output).contains("-javadoc.jar");
  }

  @Test
  void failsOnWrongArgumentCount() throws Exception {
    final Process p = new ProcessBuilder("bash", SCRIPT.toString()).redirectErrorStream(true).start();
    readAll(p);
    assertThat(p.waitFor(30, TimeUnit.SECONDS)).isTrue();
    assertThat(p.exitValue()).isNotZero();
  }

  @Test
  void refusesSnapshotVersions() throws Exception {
    write(ARTIFACT + "-0.1.0-SNAPSHOT.jar", "jar");
    write(ARTIFACT + "-0.1.0-SNAPSHOT-sources.jar", "sources");
    write(ARTIFACT + "-0.1.0-SNAPSHOT-javadoc.jar", "javadoc");
    write("pom.xml", "<project/>");
    final Result r = run("0.1.0-SNAPSHOT");
    assertThat(r.exit).isNotZero();
    assertThat(r.output).contains("SNAPSHOT");
  }
}
