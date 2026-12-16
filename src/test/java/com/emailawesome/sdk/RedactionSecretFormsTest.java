package com.emailawesome.sdk;

import static org.assertj.core.api.Assertions.assertThat;

import com.emailawesome.sdk.StubServer.Reply;
import com.emailawesome.sdk.errors.ApiException;
import com.emailawesome.sdk.model.Callback;
import com.emailawesome.sdk.model.CreateValidationRequest;
import java.util.Collections;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Data-model rule "Email token rule" step 6: each secret (API key, every callback header
 * value) is matched as given AND after the step-1 \\uXXXX decoding + NFC; identical forms count
 * once, longest first, and each form under 4 characters is skipped.
 */
class RedactionSecretFormsTest {

  private static ApiException fail(String apiKey, Reply reply, Map<String, String> headers) {
    try (StubServer server = new StubServer();
        EmailAwesomeClient client =
            EmailAwesomeClient.builder()
                .apiKey(apiKey)
                .baseUrl(server.baseUrl())
                .sleeper(m -> {})
                .jitter(() -> 0)
                .build()) {
      server.enqueue(reply);
      final Callback.Builder cb = Callback.builder().url("https://hooks.example.com/cb");
      cb.headers(headers);
      try {
        client
            .validations()
            .create(
                CreateValidationRequest.builder()
                    .email("sent@sent.test")
                    .callback(cb.build())
                    .build());
      } catch (ApiException e) {
        return e;
      }
      throw new AssertionError("expected ApiException");
    }
  }

  private static ApiException failText(String apiKey, String header, String body) {
    return fail(
        apiKey, Reply.text(400, body), Collections.singletonMap("X-Secret", header));
  }

  private static ApiException failJson(String apiKey, String header, String message) {
    return fail(
        apiKey,
        Reply.json(400, "{\"errors\":[{\"code\":\"c\",\"message\":\"" + message + "\"}]}"),
        Collections.singletonMap("X-Secret", header));
  }

  private static void assertRedacted(ApiException e, String want, String secretNotShown) {
    assertThat(e.getMessage()).isEqualTo("HTTP 400: " + want);
    assertThat(e.toString()).endsWith("HTTP 400: " + want);
    assertThat(e.messages()).containsExactly(want);
    assertThat(e.rawBody()).contains("[REDACTED]");
    assertThat(e.getMessage()).doesNotContain(secretNotShown);
    assertThat(e.toString()).doesNotContain(secretNotShown);
    assertThat(e.messages().toString()).doesNotContain(secretNotShown);
    assertThat(e.rawBody()).doesNotContain(secretNotShown);
  }

  // NFD "Cafe" + U+0301 combining acute; the body is NFC so only the NFC form of the secret matches.
  private static final String NFD = "Café-7f3a9c";
  private static final String NFC = "Café-7f3a9c";

  @Test
  void nfdHeaderValueEchoedInPlainTextBodyIsRedacted() {
    final ApiException e = failText("ea_test_key_123", NFD, "invalid header " + NFC);
    assertRedacted(e, "invalid header [REDACTED]", NFC);
    assertThat(e.rawBody()).isEqualTo("invalid header [REDACTED]");
  }

  @Test
  void nfdHeaderValueEchoedInJsonMessageIsRedacted() {
    final ApiException e = failJson("ea_test_key_123", NFD, "invalid header " + NFC);
    assertRedacted(e, "invalid header [REDACTED]", NFC);
  }

  @Test
  void headerValueWithLiteralUnicodeEscapeIsRedactedWhenEchoedDecoded() {
    final ApiException text = failText("ea_test_key_123", "k\\u0065y-secret", "invalid header key-secret");
    assertRedacted(text, "invalid header [REDACTED]", "key-secret");
    final ApiException json = failJson("ea_test_key_123", "k\\u0065y-secret", "invalid header key-secret");
    assertRedacted(json, "invalid header [REDACTED]", "key-secret");
  }

  @Test
  void apiKeyWithLiteralUnicodeEscapeIsRedactedWhenEchoedDecoded() {
    final String key = "ea_k\\u0065y_SECRET_123456";
    final ApiException text = failText(key, "unrelated-header-1", "bad credential ea_key_SECRET_123456");
    assertRedacted(text, "bad credential [REDACTED]", "ea_key_SECRET_123456");
    final ApiException json = failJson(key, "unrelated-header-1", "bad credential ea_key_SECRET_123456");
    assertRedacted(json, "bad credential [REDACTED]", "ea_key_SECRET_123456");
  }

  @Test
  void decodedFormUnderFourCharactersIsSkippedWhileRawFormStillCounts() {
    // raw form is 8 chars (kept); decoded form "eab" is 3 chars (skipped) so "eab" stays visible
    final ApiException e = failText("ea_test_key_123", "\\u0065ab", "saw eab here");
    assertThat(e.getMessage()).isEqualTo("HTTP 400: saw eab here");
    assertThat(e.messages()).containsExactly("saw eab here");
    assertThat(e.rawBody()).isEqualTo("saw eab here");
    // The body text is decoded (step 1) before any secret is matched, so a body that echoes the
    // literal `eab` is decoded to "eab" and the 8-char raw form has nothing left to match.
    // (The old assertion, doesNotContain("\\u0065ab"), held whatever the redactor did.)
    final ApiException single = failText("ea_test_key_123", "\\u0065ab", "saw \\u0065ab here");
    assertThat(single.getMessage()).isEqualTo("HTTP 400: saw eab here");
    assertThat(single.messages()).containsExactly("saw eab here");
    assertThat(single.rawBody()).isEqualTo("saw eab here");
  }

  @Test
  void doubleEscapedBodyIsCaughtByTheJsonEscapedFormNotByTheRawForm() {
    // body `saw \\u0065ab here` (two backslashes): single-pass decode yields `saw \eab here`. The raw
    // form `\u0065ab` cannot match decoded text, and the decoded form `eab` is under 4 and skipped,
    // but the JSON-escaped form `\\u0065ab`, decoded, is `\eab` (5 chars) and matches.
    // A raw-only match is impossible: the text is always decoded before matching, so raw text
    // that survives decoding equals its own decoded form (counted once).
    final ApiException e = failText("ea_test_key_123", "\\u0065ab", "saw \\\\u0065ab here");
    assertThat(e.getMessage()).isEqualTo("HTTP 400: saw [REDACTED] here");
    assertThat(e.messages()).containsExactly("saw [REDACTED] here");
    assertThat(e.rawBody()).isEqualTo("saw [REDACTED] here");
  }
}
