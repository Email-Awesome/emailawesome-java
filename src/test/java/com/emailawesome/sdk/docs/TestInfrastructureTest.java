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

/** Guards on the test infrastructure itself (pom argLines, scoped-run docs). */
class TestInfrastructureTest {

  private static final Path BASE = Path.of(System.getProperty("basedir", "")).toAbsolutePath();
  private static final Pattern ARG_LINE = Pattern.compile("<argLine>([^<]*)</argLine>");

  private static String pom() throws IOException {
    return Files.readString(BASE.resolve("pom.xml"), StandardCharsets.UTF_8);
  }

  private static List<String> argLines() throws IOException {
    final List<String> found = new ArrayList<>();
    final Matcher m = ARG_LINE.matcher(pom());
    while (m.find()) {
      found.add(m.group(1));
    }
    return found;
  }

  @Test
  void surefireArgLinesExistAndKeepTheModuleArguments() throws IOException {
    final List<String> lines = argLines();
    assertThat(lines).hasSizeGreaterThanOrEqualTo(2);
    assertThat(lines).allSatisfy(l -> assertThat(l).startsWith("${test.module.args}"));
  }

  @Test
  void noArgLineDisablesExplicitGc() throws IOException {
    // The memory tests call System.gc() to measure retained heap; disabling it makes them vacuous.
    assertThat(argLines()).isNotEmpty().allSatisfy(l -> assertThat(l).doesNotContain("DisableExplicitGC"));
  }

  @Test
  void memoryTestsRunWithA64MbHeap() throws IOException {
    // 64 MB is below the 100 MB payload, so whole-file buffering of it fails with OutOfMemoryError.
    final List<String> heaps = new ArrayList<>();
    for (final String line : argLines()) {
      final Matcher m = Pattern.compile("-Xmx(\\d+)m").matcher(line);
      if (m.find()) {
        heaps.add(m.group(1));
      }
    }
    assertThat(heaps).containsExactly("64");
  }

  @Test
  void compilerPluginVersionIsPinned() throws IOException {
    assertThat(pom())
        .containsPattern(
            "(?s)<artifactId>maven-compiler-plugin</artifactId>\\s*<version>[\\d.]+</version>");
  }

  @Test
  void readmeDocumentsScopedRuns() throws IOException {
    final String readme = Files.readString(BASE.resolve("README.md"), StandardCharsets.UTF_8);
    assertThat(readme).contains("-Dsurefire.failIfNoSpecifiedTests=false");
  }
}
