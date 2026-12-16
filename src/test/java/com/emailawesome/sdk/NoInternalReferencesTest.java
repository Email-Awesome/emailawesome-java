package com.emailawesome.sdk;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Shipped and vendored files (the OpenAPI bundle, the vendored contract corpus and the library
 * sources) must not carry internal tracker keys, test-class names or decision/task tags.
 */
class NoInternalReferencesTest {

  private static final Path BASE = Path.of(System.getProperty("basedir", "")).toAbsolutePath();

  private static final List<Path> ROOTS =
      List.of(
          Path.of("openapi"),
          Path.of("src", "test", "resources", "contracts"),
          Path.of("src", "main"));

  private static final List<Path> DOCS =
      List.of(Path.of("README.md"), Path.of("CHANGELOG.md"), Path.of("SECURITY.md"));

  private static final List<String> TEXT_SUFFIXES =
      List.of(".java", ".properties", ".txt", ".md", ".json", ".yaml", ".yml", ".xml");

  private static final Pattern INTERNAL =
      Pattern.compile("EMA-\\d|PublicSdkContractBundleTest|\\bD\\d+\\b|\\bT0\\d\\d\\b");

  private static boolean isScannable(final Path root, final Path file) {
    if (!Path.of("src", "main").equals(root)) {
      return true;
    }
    final String name = file.getFileName().toString();
    return TEXT_SUFFIXES.stream().anyMatch(name::endsWith);
  }

  private static List<Path> collectFiles() throws IOException {
    final List<Path> all = new ArrayList<>();
    for (final Path root : ROOTS) {
      final Path dir = BASE.resolve(root);
      assertThat(dir).as("scan root " + root).isDirectory();
      try (Stream<Path> s = Files.walk(dir)) {
        s.filter(Files::isRegularFile)
            .filter(f -> isScannable(root, f))
            .forEach(all::add);
      }
    }
    for (final Path doc : DOCS) {
      final Path file = BASE.resolve(doc);
      if (Files.isRegularFile(file)) {
        all.add(file);
      }
    }
    return all;
  }

  private static List<String> scan(final List<Path> files) throws IOException {
    final List<String> hits = new ArrayList<>();
    for (final Path file : files) {
      final String[] lines =
          new String(Files.readAllBytes(file), StandardCharsets.UTF_8).split("\n", -1);
      for (int i = 0; i < lines.length; i++) {
        if (INTERNAL.matcher(lines[i]).find()) {
          hits.add(BASE.relativize(file) + ":" + (i + 1));
        }
      }
    }
    return hits;
  }

  @Test
  void noInternalReferencesInShippedOrVendoredFiles() throws IOException {
    final List<Path> files = collectFiles();
    final List<String> names =
        files.stream().map(f -> BASE.relativize(f).toString().replace('\\', '/')).collect(java.util.stream.Collectors.toList());
    assertThat(names)
        .as("files scanned")
        .contains(
            "openapi/public-sdk-v1.yaml",
            "src/test/resources/contracts/redaction-cases.json",
            "README.md",
            "CHANGELOG.md");
    assertThat(scan(files)).as("internal reference hits (file:line)").isEmpty();
  }

  @Test
  void patternMatchesTaggedSamples() {
    for (final String sample :
        List.of("see EMA-883", "PublicSdkContractBundleTest", "per D18 ruling", "task T063")) {
      assertThat(INTERNAL.matcher(sample).find()).as(sample).isTrue();
    }
    assertThat(INTERNAL.matcher("d3adbeef0123 semiconductor").find()).isFalse();
  }
}
