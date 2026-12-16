package com.emailawesome.sdk;

import static org.assertj.core.api.Assertions.assertThat;

import com.emailawesome.sdk.StubServer.Reply;
import com.emailawesome.sdk.errors.ApiException;
import com.emailawesome.sdk.model.Callback;
import com.emailawesome.sdk.model.CreateValidationRequest;
import java.util.Collections;
import org.junit.jupiter.api.Test;

/**
 * Data-model rule "Email token rule" step 6 (human decision 2026-11-24): each secret is
 * also matched in its JSON string escaping (quote, backslash, control characters), so a body that
 * looks like JSON but fails to parse (redacted as plain text) does not leak a callback header value
 * that appears JSON-escaped. All forms are replaced longest first; the under-4 skip applies to each
 * form.
 */
class RedactionJsonEscapedFormTest {

  private static ApiException fail(String header, String body) {
    try (StubServer server = new StubServer();
        EmailAwesomeClient client =
            EmailAwesomeClient.builder()
                .apiKey("ea_test_key_123")
                .baseUrl(server.baseUrl())
                .sleeper(m -> {})
                .jitter(() -> 0)
                .build()) {
      server.enqueue(Reply.text(400, body));
      final Callback.Builder cb = Callback.builder().url("https://hooks.example.com/cb");
      cb.headers(Collections.singletonMap("X-Secret", header));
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

  private static void assertRedactedEverywhere(ApiException e, String want, String leaked) {
    assertThat(e.getMessage()).isEqualTo("HTTP 400: " + want);
    assertThat(e.messages()).containsExactly(want);
    assertThat(e.rawBody()).isEqualTo(want);
    assertThat(e.getMessage()).doesNotContain(leaked);
    assertThat(e.messages().toString()).doesNotContain(leaked);
    assertThat(e.rawBody()).doesNotContain(leaked);
  }

  @Test
  void quoteInHeaderValueEchoedInTruncatedJsonIsRedacted() {
    final ApiException e =
        fail(
            "ab\"cd-secret",
            "{\"errors\":[{\"code\":\"c\",\"message\":\"bad header ab\\\"cd-secret");
    assertRedactedEverywhere(
        e, "{\"errors\":[{\"code\":\"c\",\"message\":\"bad header [REDACTED]", "cd-secret");
  }

  @Test
  void backslashInHeaderValueEchoedInTruncatedJsonIsRedacted() {
    final ApiException e =
        fail(
            "ab\\cd-secret",
            "{\"errors\":[{\"code\":\"c\",\"message\":\"bad header ab\\\\cd-secret");
    assertRedactedEverywhere(
        e, "{\"errors\":[{\"code\":\"c\",\"message\":\"bad header [REDACTED]", "cd-secret");
  }

  @Test
  void tabAndNewlineInHeaderValueEchoedInTruncatedJsonAreRedacted() {
    final ApiException tab =
        fail(
            "ab\tcd-secret",
            "{\"errors\":[{\"code\":\"c\",\"message\":\"bad header ab\\tcd-secret");
    assertRedactedEverywhere(
        tab, "{\"errors\":[{\"code\":\"c\",\"message\":\"bad header [REDACTED]", "cd-secret");
    final ApiException nl =
        fail(
            "ab\ncd-secret",
            "{\"errors\":[{\"code\":\"c\",\"message\":\"bad header ab\\ncd-secret");
    assertRedactedEverywhere(
        nl, "{\"errors\":[{\"code\":\"c\",\"message\":\"bad header [REDACTED]", "cd-secret");
    final ApiException unicode =
        fail(
            "ab\u0001cd-secret",
            "{\"errors\":[{\"code\":\"c\",\"message\":\"bad header ab\\u0001cd-secret");
    assertRedactedEverywhere(
        unicode, "{\"errors\":[{\"code\":\"c\",\"message\":\"bad header [REDACTED]", "cd-secret");
  }

  @Test
  void escapedFormInBodyMadeUnparseableByOverLimitNumberIsRedacted() {
    final String digits = "1".repeat(1001);
    final String prefix = "{\"n\":" + digits + ",\"errors\":[{\"code\":\"c\",\"message\":\"bad header ";
    final ApiException e = fail("ab\"cd-secret", prefix + "ab\\\"cd-secret\"}]}");
    assertRedactedEverywhere(e, prefix + "[REDACTED]\"}]}", "cd-secret");
  }

  @Test
  void escapedFormShorterThanFourCharactersIsSkipped() {
    // raw form `a"` (2) and escaped form `a\"` (3) are both under 4: nothing is redacted
    final String body = "{\"errors\":[{\"code\":\"c\",\"message\":\"bad a\\\" here";
    final ApiException e = fail("a\"", body);
    assertThat(e.getMessage()).isEqualTo("HTTP 400: " + body);
    assertThat(e.messages()).containsExactly(body);
    assertThat(e.rawBody()).isEqualTo(body);
  }

  @Test
  void escapedFormOfFourCharactersIsMatchedEvenWhenRawFormIsUnderFour() {
    // raw `a"b` (3) is skipped; escaped `a\"b` (4) is matched
    final ApiException e =
        fail("a\"b", "{\"errors\":[{\"code\":\"c\",\"message\":\"bad a\\\"b here");
    assertRedactedEverywhere(
        e, "{\"errors\":[{\"code\":\"c\",\"message\":\"bad [REDACTED] here", "a\\\"b");
  }

  @Test
  void guardParsedJsonBodyStillRedactsDecodedValue() {
    final ApiException e =
        fail(
            "ab\"cd-secret",
            "{\"errors\":[{\"code\":\"c\",\"message\":\"bad header ab\\\"cd-secret\"}]}");
    assertThat(e.getMessage()).isEqualTo("HTTP 400: bad header [REDACTED]");
    assertThat(e.messages()).containsExactly("bad header [REDACTED]");
    assertThat(e.rawBody()).doesNotContain("cd-secret");
  }

  // --- JSON form is matched after step-1 decoding and NFC ---

  private static final String PFX = "{\"errors\":[{\"code\":\"c\",\"message\":\"bad header ";

  @Test
  void quoteAndControlCharacterEchoedEscapedIsRedacted() {
    final ApiException e = fail("ab\"cd\u0001-secret", PFX + "ab\\\"cd\\u0001-secret");
    assertRedactedEverywhere(e, PFX + "[REDACTED]", "-secret");
  }

  @Test
  void secretContainingLiteralBackslashUEchoedEscapedIsRedacted() {
    final ApiException e = fail("x\\u0041yz-secret", PFX + "x\\\\u0041yz-secret");
    assertRedactedEverywhere(e, PFX + "[REDACTED]", "yz-secret");
  }

  @Test
  void decomposedSecretWithQuoteEchoedEscapedAndComposedIsRedacted() {
    final ApiException e =
        fail("Cafe\u0301\"-7f3a9c", PFX + "Caf\u00e9\\\"-7f3a9c");
    assertRedactedEverywhere(e, PFX + "[REDACTED]", "7f3a9c");
  }

  @Test
  void loneSurrogateEchoedAsLowercaseEscapeIsRedacted() {
    final ApiException e = fail("tok\ud800en-secret", PFX + "tok\\ud800en-secret");
    assertRedactedEverywhere(e, PFX + "[REDACTED]", "en-secret");
  }

  // --- uppercase-hex lone surrogates and control characters end to end ---

  @Test
  void loneHighSurrogateEchoedAsUppercaseEscapeIsRedacted() {
    final ApiException e = fail("tok\ud800en-secret", PFX + "tok\\uD800en-secret");
    assertRedactedEverywhere(e, PFX + "[REDACTED]", "en-secret");
  }

  @Test
  void loneLowSurrogateEchoedAsLowercaseAndUppercaseEscapeIsRedacted() {
    final ApiException lower = fail("tok\udc00en-secret", PFX + "tok\\udc00en-secret");
    assertRedactedEverywhere(lower, PFX + "[REDACTED]", "en-secret");
    final ApiException upper = fail("tok\udc00en-secret", PFX + "tok\\uDC00en-secret");
    assertRedactedEverywhere(upper, PFX + "[REDACTED]", "en-secret");
  }

  @Test
  void loneSurrogateEchoedRawIsRedactedAsGuard() {
    // a lone surrogate cannot cross the wire as UTF-8, so this goes straight to the redactor
    assertThat(
            Redactor.redactText(
                "bad tok\ud800en-secret end", Collections.singletonList("tok\ud800en-secret")))
        .isEqualTo("bad [REDACTED] end");
  }

  @Test
  void everyControlCharacterInAHeaderValueIsRedactedWhenEchoedJsonEscaped() {
    final String[][] cases = {
      {"\r", "\\r"},
      {"\b", "\\b"},
      {"\f", "\\f"},
      {"\u001f", "\\u001f"},
      // same control character, upper-case hex digit in the JSON escape: both hex cases must match
      {"\u001F", "\\u001F"},
      {"\u0000", "\\u0000"},
    };
    for (final String[] c : cases) {
      final ApiException e = fail("ab" + c[0] + "cd-secret", PFX + "ab" + c[1] + "cd-secret");
      assertRedactedEverywhere(e, PFX + "[REDACTED]", "cd-secret");
    }
  }

  @Test
  void controlCharacterInAHeaderValueEchoedRawInPlainTextIsRedacted() {
    for (final String c : new String[] {"\u0001", "\u001f", "\u007f", "\u0008", "\n", "\t"}) {
      final ApiException e = fail("ab" + c + "cd-secret", "bad ab" + c + "cd-secret end");
      assertRedactedEverywhere(e, "bad [REDACTED] end", "cd-secret");
    }
  }

  @Test
  void controlCharacterInAHeaderValueEchoedInAParsedJsonMessageIsRedacted() {
    for (final String c : new String[] {"\u0001", "\u001f", "\u0008", "\n", "\t", "\r"}) {
      final String escaped =
          c.equals("\n") ? "\\n" : c.equals("\t") ? "\\t" : c.equals("\r") ? "\\r"
              : String.format("\\u%04x", (int) c.charAt(0));
      final ApiException e =
          fail(
              "ab" + c + "cd-secret",
              "{\"errors\":[{\"code\":\"c\",\"message\":\"bad ab" + escaped + "cd-secret\"}]}");
      assertThat(e.getMessage()).isEqualTo("HTTP 400: bad [REDACTED]");
      assertThat(e.messages()).containsExactly("bad [REDACTED]");
      assertThat(e.rawBody()).doesNotContain("cd-secret");
    }
  }
}
