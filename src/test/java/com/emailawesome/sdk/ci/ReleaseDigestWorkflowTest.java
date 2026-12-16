package com.emailawesome.sdk.ci;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The build job records the SHA-256 of every artifact to deploy; publish verifies them right before deploying. */
class ReleaseDigestWorkflowTest {

  private static final Path BASE = Path.of(System.getProperty("basedir", "")).toAbsolutePath();
  private static final List<String> OUTPUTS = List.of("jar_sha256", "sources_sha256", "javadoc_sha256", "pom_sha256");

  private static JsonNode job(final String name) throws IOException {
    final JsonNode root =
        new ObjectMapper(new YAMLFactory()).readTree(Files.readString(BASE.resolve(".github/workflows/release.yml")));
    return root.path("jobs").path(name);
  }

  private static int indexOfStep(final JsonNode steps, final String name) {
    for (int i = 0; i < steps.size(); i++) {
      if (name.equals(steps.get(i).path("name").asText())) {
        return i;
      }
    }
    return -1;
  }

  @Test
  void buildJobExposesTheSha256OfEachArtifactAsJobOutputs() throws IOException {
    final JsonNode build = job("build");
    for (final String output : OUTPUTS) {
      assertThat(build.path("outputs").path(output).asText())
          .as("build output " + output)
          .matches("\\$\\{\\{ steps\\.digest\\.outputs\\." + output + " \\}\\}");
    }
    final int step = indexOfStep(build.path("steps"), "Record the artifact SHA-256 digests");
    assertThat(step).isNotNegative();
    final JsonNode digest = build.path("steps").get(step);
    assertThat(digest.path("id").asText()).isEqualTo("digest");
    for (final String output : OUTPUTS) {
      assertThat(digest.path("run").asText()).contains(output + "=").contains("GITHUB_OUTPUT");
    }
    assertThat(digest.path("run").asText()).contains("sha256sum");
  }

  @Test
  void publishVerifiesTheBuildDigestsAsTheStepImmediatelyBeforeDeploy() throws IOException {
    final JsonNode steps = job("publish").path("steps");
    final int deploy = indexOfStep(steps, "Deploy to Maven Central");
    assertThat(deploy).isPositive();
    final JsonNode verify = steps.get(deploy - 1);
    assertThat(verify.path("name").asText()).isEqualTo("Verify artifacts against the build job SHA-256 digests");
    assertThat(verify.path("shell").asText()).isEqualTo("bash");
    assertThat(verify.path("run").asText()).contains(".github/scripts/verify-release-digests.sh");
    final Map<String, String> expected =
        Map.of(
            "JAR_SHA256", "jar_sha256",
            "SOURCES_SHA256", "sources_sha256",
            "JAVADOC_SHA256", "javadoc_sha256",
            "POM_SHA256", "pom_sha256");
    for (final Map.Entry<String, String> e : expected.entrySet()) {
      assertThat(verify.path("env").path(e.getKey()).asText())
          .as(e.getKey())
          .isEqualTo("${{ needs.build.outputs." + e.getValue() + " }}");
    }
    assertThat(steps.get(indexOfStep(steps, "Deployed artifacts match the attested SHA-256")).path("run").asText())
        .contains("sha256sum");
    assertThat(indexOfStep(steps, "Deployed artifacts match the attested SHA-256")).isGreaterThan(deploy);
  }

  @Test
  void digestStepRunsWithPipefailAndFailsOnEmptyDigest() throws IOException {
    final JsonNode steps = job("build").path("steps");
    final JsonNode digest = steps.get(indexOfStep(steps, "Record the artifact SHA-256 digests"));
    assertThat(digest.path("shell").asText()).isEqualTo("bash");
    assertThat(digest.path("run").asText()).contains("-z");
  }

  private static final String VERSION = "1.2.3";
  private static final List<String> SUFFIXES = List.of(".jar", "-sources.jar", "-javadoc.jar", ".pom");

  private static String sha(final byte[] bytes) throws Exception {
    final StringBuilder hex = new StringBuilder();
    for (final byte b : MessageDigest.getInstance("SHA-256").digest(bytes)) {
      hex.append(String.format("%02x", b));
    }
    return hex.toString();
  }

  private static Map<String, String> fixtures(final Path work) throws Exception {
    Files.createDirectories(work.resolve("release-artifacts"));
    Files.createDirectories(work.resolve("target"));
    final String[] keys = {"JAR_SHA256", "SOURCES_SHA256", "JAVADOC_SHA256", "POM_SHA256"};
    final java.util.HashMap<String, String> env = new java.util.HashMap<>();
    env.put("VERSION", VERSION);
    for (int i = 0; i < SUFFIXES.size(); i++) {
      final byte[] content = ("content" + i).getBytes(StandardCharsets.UTF_8);
      final String name = "emailawesome-java-" + VERSION + SUFFIXES.get(i);
      Files.write(work.resolve("release-artifacts").resolve(name), content);
      Files.write(work.resolve("target").resolve(name), content);
      env.put(keys[i], sha(content));
    }
    return env;
  }

  private static int run(final Path work, final Map<String, String> env) throws Exception {
    final ProcessBuilder pb = new ProcessBuilder("bash", BASE.resolve(".github/scripts/verify-release-digests.sh").toString());
    pb.directory(work.toFile());
    pb.environment().putAll(env);
    pb.redirectErrorStream(true);
    pb.redirectOutput(work.resolve("out.log").toFile());
    final Process p = pb.start();
    assertThat(p.waitFor(30, TimeUnit.SECONDS)).isTrue();
    return p.exitValue();
  }

  private static void assertRejected(final Path work, final Map<String, String> env) throws Exception {
    assertThat(run(work, env)).isNotZero();
    assertThat(Files.readString(work.resolve("out.log"))).contains("::error::");
  }

  private static String name(final int i) {
    return "emailawesome-java-" + VERSION + SUFFIXES.get(i);
  }

  @Test
  void scriptPassesWhenEverythingMatches(@TempDir final Path work) throws Exception {
    assertThat(run(work, fixtures(work))).isZero();
  }

  @Test
  void scriptFailsWhenADownloadedByteChanged(@TempDir final Path work) throws Exception {
    final Map<String, String> env = fixtures(work);
    Files.writeString(work.resolve("release-artifacts").resolve(name(0)), "tampered");
    assertRejected(work, env);
  }

  @Test
  void scriptFailsWhenARebuiltByteChanged(@TempDir final Path work) throws Exception {
    final Map<String, String> env = fixtures(work);
    Files.writeString(work.resolve("target").resolve(name(3)), "tampered");
    assertRejected(work, env);
  }

  @Test
  void scriptFailsWhenAFileIsMissing(@TempDir final Path work) throws Exception {
    final Map<String, String> env = fixtures(work);
    Files.delete(work.resolve("release-artifacts").resolve(name(1)));
    assertRejected(work, env);
  }

  @Test
  void scriptFailsOnAnExtraFile(@TempDir final Path work) throws Exception {
    final Map<String, String> env = fixtures(work);
    Files.writeString(work.resolve("release-artifacts").resolve("extra.txt"), "x");
    assertRejected(work, env);
  }

  @Test
  void scriptFailsOnAnEmptyExpectedDigest(@TempDir final Path work) throws Exception {
    final Map<String, String> env = fixtures(work);
    env.put("SOURCES_SHA256", "");
    assertRejected(work, env);
  }

  @Test
  void noRunStepInterpolatesExpressionsDirectly() throws IOException {
    for (final String name : List.of("build", "attest", "publish")) {
      for (final JsonNode step : job(name).path("steps")) {
        assertThat(step.path("run").asText()).as(name + ": " + step.path("name").asText()).doesNotContain("${{");
      }
    }
  }
}
