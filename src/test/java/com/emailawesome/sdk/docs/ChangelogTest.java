package com.emailawesome.sdk.docs;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * The release flow dates the CHANGELOG in the commit that is then tagged. A dated heading is
 * therefore allowed only for the version being released (the pom version), never for any other
 * version. An undated heading is always fine. No git lookups: they are wrong in worktrees and
 * tagless clones.
 */
class ChangelogTest {

  private static final Path BASE = Path.of(System.getProperty("basedir", "")).toAbsolutePath();
  private static final Pattern DATED =
      Pattern.compile("(?m)^## \\[(\\d+\\.\\d+\\.\\d+[^\\]]*)\\]\\s+-\\s+\\d{4}-\\d{2}-\\d{2}\\s*$");
  private static final Pattern POM_VERSION =
      Pattern.compile("<artifactId>emailawesome-java</artifactId>\\s*<version>([^<]+)</version>");

  /** Dated version headings whose version is not {@code releasing}. */
  static List<String> datedForOtherVersions(final String changelog, final String releasing) {
    final Matcher m = DATED.matcher(changelog);
    final List<String> bad = new ArrayList<>();
    while (m.find()) {
      if (!m.group(1).equals(releasing)) {
        bad.add(m.group());
      }
    }
    return bad;
  }

  private static String pomVersion() throws IOException {
    final Matcher m = POM_VERSION.matcher(Files.readString(BASE.resolve("pom.xml"), StandardCharsets.UTF_8));
    assertThat(m.find()).as("project version in pom.xml").isTrue();
    return m.group(1).strip();
  }

  @Test
  void undatedHeadingsAreAlwaysFine() {
    assertThat(datedForOtherVersions("## [Unreleased]\n\n## [0.1.0]\n\n## [0.0.9]\n", "0.1.0")).isEmpty();
  }

  @Test
  void aDatedHeadingForTheVersionBeingReleasedIsAllowed() {
    assertThat(datedForOtherVersions("## [0.2.0] - 2026-12-01\n", "0.2.0")).isEmpty();
  }

  @Test
  void aDatedHeadingForAnyOtherVersionIsRefused() {
    assertThat(datedForOtherVersions("## [0.1.0] - 2026-11-24\n## [0.2.0] - 2026-12-01\n", "0.2.0"))
        .containsExactly("## [0.1.0] - 2026-11-24");
  }

  @Test
  void aDatedHeadingForAPreviousReleaseIsNotValidatedAgainstTags() {
    // Dated history is kept once released; only the pom version may be freshly dated, so a past version
    // heading is refused here unless it is the pom version. (No tag lookup is made.)
    assertThat(datedForOtherVersions("## [0.1.0] - 2026-11-24\n", "0.1.1")).hasSize(1);
  }

  @Test
  void theRealChangelogDatesOnlyThePomVersion() throws IOException {
    final Path changelog = BASE.resolve("CHANGELOG.md");
    assertThat(changelog).exists();
    assertThat(datedForOtherVersions(Files.readString(changelog, StandardCharsets.UTF_8), pomVersion()))
        .as("dated CHANGELOG headings for a version other than the pom version")
        .isEmpty();
  }

  @Test
  void theTestReadsNoGitState() throws IOException {
    final String self =
        Files.readString(
            BASE.resolve("src/test/java/com/emailawesome/sdk/docs/ChangelogTest.java"),
            StandardCharsets.UTF_8);
    assertThat(self.replaceAll("(?s)/\\*\\*.*?\\*/", "")).doesNotContain("\"." + "git/");
  }
}
