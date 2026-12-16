package com.emailawesome.sdk.ci;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Map;
import java.util.List;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/** ACTIONS-LOCK.md matches the workflow pins, and the release path pins its toolchain. */
class WorkflowPinsTest {

  private static final Path BASE = Path.of(System.getProperty("basedir", "")).toAbsolutePath();
  private static final Path WORKFLOWS = BASE.resolve(".github/workflows");
  private static final Pattern LOCK_ROW =
      Pattern.compile("(?m)^\\|\\s*([\\w./-]+)\\s*\\|\\s*([0-9a-f]{40})\\s*\\|\\s*(\\S+)\\s*\\|\\s*([^|]+?)\\s*\\|\\s*$");

  private static String read(final Path p) throws IOException {
    return Files.readString(p, StandardCharsets.UTF_8);
  }

  private static List<Path> workflowFiles() throws IOException {
    return WorkflowPins.files(WORKFLOWS);
  }

  private static String name(final Path f) {
    return f.getFileName().toString().replaceAll("\\.ya?ml$", "");
  }

  @Test
  void everyUsesIsPinnedToAFullShaWithAVersionComment() throws IOException {
    final List<String> bad = new ArrayList<>();
    for (final Path f : workflowFiles()) {
      final WorkflowPins.Parsed p = WorkflowPins.parse(read(f));
      for (final String problem : p.problems) {
        bad.add(name(f) + ": " + problem);
      }
      assertThat(p.uses).as("uses: keys in " + f).isNotEmpty();
    }
    assertThat(bad).isEmpty();
  }

  @Test
  void actionsLockMatchesTheWorkflowPins() throws IOException {
    // key = action + sha + version; value = workflows using it
    final Map<String, TreeSet<String>> fromWorkflows = new TreeMap<>();
    for (final Path f : workflowFiles()) {
      for (final WorkflowPins.Use u : WorkflowPins.parse(read(f)).uses) {
        fromWorkflows
            .computeIfAbsent(u.action + " " + u.ref + " " + u.version, k -> new TreeSet<>())
            .add(name(f));
      }
    }
    final Map<String, TreeSet<String>> fromLock = new TreeMap<>();
    final Matcher r = LOCK_ROW.matcher(read(WORKFLOWS.resolve("ACTIONS-LOCK.md")));
    while (r.find()) {
      final TreeSet<String> used = new TreeSet<>();
      for (final String w : r.group(4).split(",")) {
        used.add(w.strip());
      }
      fromLock.put(r.group(1) + " " + r.group(2) + " " + r.group(3), used);
    }
    assertThat(fromLock).isEqualTo(fromWorkflows);
  }

  @Test
  void wrapperDistributionChecksumIsPinnedAndVerifiedInCi() throws IOException {
    final String props = read(BASE.resolve(".mvn/wrapper/maven-wrapper.properties"));
    assertThat(props).containsPattern("(?m)^distributionSha256Sum=[0-9a-f]{64}$");
    final String ci = read(WORKFLOWS.resolve("ci.yml"));
    assertThat(ci).contains("distributionSha256Sum").contains("distributionUrl").contains("sha256sum");
  }

  @Test
  void mavenHelpAndDependencyPluginsAreInvokedWithPinnedVersions() throws IOException {
    for (final Path f : workflowFiles()) {
      final String text = read(f);
      assertThat(text).as(name(f)).doesNotContain("help:evaluate").doesNotContain(" dependency:list");
    }
    final String release = read(WORKFLOWS.resolve("release.yml"));
    assertThat(release)
        .containsPattern("org\\.apache\\.maven\\.plugins:maven-help-plugin:\\d+\\.\\d+\\.\\d+:evaluate")
        .containsPattern("org\\.apache\\.maven\\.plugins:maven-dependency-plugin:\\d+\\.\\d+\\.\\d+:list");
  }

  @Test
  void buildAndPublishPinTheJdkPatchRelease() throws IOException {
    final Matcher m = Pattern.compile("java-version:\\s*'?(\\S+?)'?\\s*$", Pattern.MULTILINE).matcher(read(WORKFLOWS.resolve("release.yml")));
    int n = 0;
    while (m.find()) {
      n++;
      // setup-java treats a version with build metadata as an exact pin (semver compareBuild), so it must be the full
      // Temurin release name, e.g. 21.0.9+10.0.LTS; the short 21.0.9+10 matches no release and the job fails.
      assertThat(m.group(1)).matches("\\d+\\.\\d+\\.\\d+\\+\\d+\\.\\d+\\.LTS");
    }
    assertThat(n).as("setup-java steps in release.yml").isEqualTo(2);
  }

  @Test
  void codeqlDoesNotUseTheMavenCache() throws IOException {
    assertThat(read(WORKFLOWS.resolve("codeql.yml"))).doesNotContain("cache: maven");
  }

  @Test
  void thePomIsAttestedAndComparedLikeTheJars() throws IOException {
    final String release = read(WORKFLOWS.resolve("release.yml"));
    assertThat(release).containsPattern("subject-path:[^\\n]*\\.pom").contains("emailawesome-java-$VERSION.pom");
  }

  @Test
  void publishComparesSha256OfRebuiltAndAttestedArtifactsBeforeAndAfterDeploy() throws IOException {
    final String release = read(WORKFLOWS.resolve("release.yml"));
    final int publish = release.indexOf("\n  publish:");
    assertThat(publish).isPositive();
    final String job = release.substring(publish);
    final int deploy = job.indexOf("Deploy to Maven Central");
    assertThat(deploy).isPositive();
    assertThat(job.substring(0, deploy)).contains("sha256sum").doesNotContain("cmp -s");
    assertThat(job.substring(deploy)).as("post-deploy re-check").contains("sha256sum");
    assertThat(job.substring(deploy)).as("post-deploy re-check covers the pom").contains("-javadoc.jar .pom");
  }

  @Test
  void pomFixesTheOutputTimestampForReproducibleBuilds() throws IOException {
    assertThat(read(BASE.resolve("pom.xml")))
        .containsPattern("<project\\.build\\.outputTimestamp>\\d{4}-\\d{2}-\\d{2}T[^<]+</project\\.build\\.outputTimestamp>");
  }
}
