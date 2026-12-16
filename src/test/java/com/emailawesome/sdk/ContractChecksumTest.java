package com.emailawesome.sdk;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** The vendored OpenAPI bundle must match its sha256 sidecar (sha256sum format). */
class ContractChecksumTest {

  private static final Path BASE = Paths.get(System.getProperty("basedir", "")).toAbsolutePath();
  private static final Path BUNDLE = BASE.resolve("openapi").resolve("public-sdk-v1.yaml");
  private static final Path SIDECAR = BASE.resolve("openapi").resolve("public-sdk-v1.yaml.sha256");
  private static final String FORMAT_PROBLEM =
      "sidecar is not exactly one \"<sha256>  public-sdk-v1.yaml\" line";
  private static final Pattern SIDECAR_LINE =
      Pattern.compile("^([0-9a-f]{64}) {2}(public-sdk-v1\\.yaml)\\n$");

  @TempDir Path scratch;

  /** Returns the checksum problems (empty when the bundle bytes match the sidecar). */
  static List<String> check(final Path bundle, final Path sidecar) throws IOException {
    final List<String> problems = new ArrayList<>();
    if (!Files.exists(sidecar)) {
      problems.add("sidecar missing");
      return problems;
    }
    final Matcher m =
        SIDECAR_LINE.matcher(new String(Files.readAllBytes(sidecar), StandardCharsets.UTF_8));
    if (!m.matches()) {
      problems.add(FORMAT_PROBLEM);
      return problems;
    }
    final String actual = sha256(Files.readAllBytes(bundle));
    if (!m.group(1).equals(actual)) {
      problems.add("hash mismatch: " + m.group(1) + " != " + actual);
    }
    return problems;
  }

  private static String sha256(final byte[] bytes) {
    try {
      final StringBuilder hex = new StringBuilder();
      for (final byte b : MessageDigest.getInstance("SHA-256").digest(bytes)) {
        hex.append(String.format("%02x", b));
      }
      return hex.toString();
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  private static String repeat(final String c) {
    final StringBuilder sb = new StringBuilder();
    for (int i = 0; i < 64; i++) {
      sb.append(c);
    }
    return sb.toString();
  }

  private Path sidecar(final String name, final String content) throws IOException {
    final Path p = scratch.resolve(name);
    Files.write(p, content.getBytes(StandardCharsets.UTF_8));
    return p;
  }

  @Test
  void bundleIsNotEmpty() throws IOException {
    assertThat(Files.readAllBytes(BUNDLE)).isNotEmpty();
  }

  @Test
  void sidecarExistsAndMatchesTheVendoredBundleBytes() throws IOException {
    assertThat(SIDECAR).exists();
    assertThat(BUNDLE).exists();
    assertThat(check(BUNDLE, SIDECAR)).isEmpty();
  }

  @Test
  void aOneByteChangeToTheBundleYieldsExactlyAHashMismatch() throws IOException {
    final byte[] bytes = Files.readAllBytes(BUNDLE);
    assertThat(bytes).as("vendored bundle").isNotEmpty();
    final Path copy = scratch.resolve("public-sdk-v1.yaml");
    Files.write(copy, bytes);
    assertThat(check(copy, SIDECAR)).as("unmodified copy").isEmpty();
    bytes[0] = (byte) (bytes[0] ^ 0x01);
    final Path flipped = scratch.resolve("flipped").resolve("public-sdk-v1.yaml");
    Files.createDirectories(flipped.getParent());
    Files.write(flipped, bytes);
    final List<String> problems = check(flipped, SIDECAR);
    assertThat(problems).hasSize(1);
    assertThat(problems.get(0)).startsWith("hash mismatch");
  }

  @Test
  void reportsAMissingSidecar() throws IOException {
    assertThat(check(BUNDLE, scratch.resolve("absent.sha256"))).containsExactly("sidecar missing");
  }

  @Test
  void reportsAWrongFilenameField() throws IOException {
    final String hash = sha256(Files.readAllBytes(BUNDLE));
    final Path p = sidecar("wrong-name.sha256", hash + "  other.yaml\n");
    assertThat(check(BUNDLE, p)).containsExactly(FORMAT_PROBLEM);
  }

  @ParameterizedTest(name = "malformed sidecar: {0}")
  @CsvSource(
      delimiter = '|',
      value = {
        "short hash|abc123  public-sdk-v1.yaml\\n",
        "single space separator|HASH public-sdk-v1.yaml\\n",
        "missing trailing newline|HASH  public-sdk-v1.yaml",
        "extra line|HASH  public-sdk-v1.yaml\\nextra\\n",
        "uppercase hex|UPPER  public-sdk-v1.yaml\\n",
        "empty file|"
      })
  void reportsAMalformedLine(final String label, final String raw) throws IOException {
    final String content =
        (raw == null ? "" : raw)
            .replace("UPPER", repeat("A"))
            .replace("HASH", repeat("a"))
            .replace("\\n", "\n");
    final Path p = sidecar("malformed.sha256", content);
    assertThat(check(BUNDLE, p)).containsExactly(FORMAT_PROBLEM);
  }
}
