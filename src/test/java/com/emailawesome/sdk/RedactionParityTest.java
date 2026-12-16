package com.emailawesome.sdk;

import static org.assertj.core.api.Assertions.assertThat;

import com.emailawesome.sdk.StubServer.Reply;
import com.emailawesome.sdk.errors.ApiException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Behaviours pinned per SDK rather than in the shared corpus: the nesting limit, the partial token
 * after the 64 KiB link-body cut, key position on a redacted-key collision, and the plus/space forms
 * of link query values.
 */
class RedactionParityTest {
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final int LINK_BODY_LIMIT = 64 * 1024;

  private static String repeat(String s, int n) {
    final StringBuilder b = new StringBuilder(s.length() * n);
    for (int i = 0; i < n; i++) {
      b.append(s);
    }
    return b.toString();
  }

  private static ApiException mapped(String body, String callbackSecret) {
    final Redactor redactor =
        new Redactor("ea_test_key_123").withSecrets(Collections.singletonList(callbackSecret));
    return new ErrorMapper(redactor).map(400, body, null, false, redactor);
  }

  // ---- deeper than 1,000 levels is plain text, still redacted, never throws ----

  @Test
  void bodyNestedDeeperThanAThousandLevelsIsPlainTextAndStillRedacted() {
    for (final int depth : new int[] {1001, 5000}) {
      final String body = repeat("[", depth) + "\"john@example.com zz-secret-9\"" + repeat("]", depth);
      final ApiException e = mapped(body, "zz-secret-9");
      final Redactor redactor =
          new Redactor("ea_test_key_123").withSecrets(Collections.singletonList("zz-secret-9"));
      assertThat(e.rawBody()).isEqualTo(Redactor.cap(redactor.redactText(body)));
      assertThat(e.rawBody()).doesNotContain("john", "example", "zz-secret-9");
      assertThat(e.rawBody()).contains("[EMAIL]").contains("[REDACTED]");
      assertThat(e.getMessage()).doesNotContain("john", "example", "zz-secret-9");
      assertThat(e.messages()).hasSize(1);
    }
  }

  @Test
  void objectBodyNestedDeeperThanAThousandLevelsIsPlainTextAndStillRedacted() {
    final int depth = 1500;
    final String body = repeat("{\"a\":", depth) + "\"zz-secret-9\"" + repeat("}", depth);
    final ApiException e = mapped(body, "zz-secret-9");
    assertThat(e.rawBody()).isEqualTo(body.replace("zz-secret-9", "[REDACTED]"));
  }

  @Test
  void bodyNestedExactlyAThousandLevelsIsStillDecodedAndRedacted() throws Exception {
    final int depth = 1000;
    final String body = repeat("[", depth - 1) + "\"zz-secret-9\"" + repeat("]", depth - 1);
    final ApiException e = mapped(body, "zz-secret-9");
    assertThat(e.rawBody()).isEqualTo(body.replace("zz-secret-9", "[REDACTED]"));
    assertThat(JSON.readTree(e.rawBody())).isNotNull();
  }

  // ---- after the 64 KiB link-body cut the final partial token is dropped ----

  private static ApiException linkHostError(Path dir, String query, Reply reply) {
    try (StubServer api = new StubServer();
        StubServer linkHost = new StubServer();
        EmailAwesomeClient client =
            EmailAwesomeClient.builder()
                .apiKey("ea_test_key_123")
                .baseUrl(api.baseUrl())
                .sleeper(m -> {})
                .jitter(() -> 0)
                .build()) {
      api.enqueue(
          Reply.json(
              201,
              "{\"id\":\"e-1\",\"download_link\":\"" + linkHost.baseUrl() + "/f?" + query + "\"}"));
      linkHost.enqueue(reply);
      try {
        client.lists().download("l-1", dir.resolve("o.csv"), null);
      } catch (ApiException e) {
        return e;
      }
      throw new AssertionError("expected ApiException");
    }
  }

  @Test
  void aQueryValueStraddlingTheCutLeaksNoPrefix(@TempDir Path dir) {
    // the cut falls after "abcd12", inside the value abcd1234efgh
    final String body = repeat(" ", LINK_BODY_LIMIT - 6) + "abcd1234efgh tail";
    final ApiException e = linkHostError(dir, "sig=abcd1234efgh", Reply.text(404, body));
    assertThat(e.rawBody()).doesNotContain("abcd");
    assertThat(e.messages().toString()).doesNotContain("abcd");
    assertThat(e.getMessage()).doesNotContain("abcd");
  }

  @Test
  void anEmailStraddlingTheCutLeaksNoPrefix(@TempDir Path dir) {
    final String body = repeat(" ", LINK_BODY_LIMIT - 8) + "john.smith@example.com tail";
    final ApiException e = linkHostError(dir, "sig=abcd1234efgh", Reply.text(404, body));
    assertThat(e.rawBody()).doesNotContain("john", "smith");
    assertThat(e.getMessage()).doesNotContain("john", "smith");
  }

  @Test
  void aCompleteLastTokenBeforeTheCutIsStillKept(@TempDir Path dir) {
    // the last separator sits exactly at the cut: nothing partial follows it, nothing is dropped
    final String body = repeat("x ", LINK_BODY_LIMIT / 2) + "more text";
    final ApiException e = linkHostError(dir, "sig=abcd1234efgh", Reply.text(404, body));
    assertThat(e.rawBody()).isEqualTo(repeat("x ", LINK_BODY_LIMIT / 2));
  }

  // ---- colliding redacted keys, later value wins, first key's position kept ----

  @Test
  void collidingRedactedKeysKeepTheFirstPositionAndTheLaterValue() throws Exception {
    final JsonNode in =
        JSON.readTree("{\"k-secret1\":\"one\",\"mid\":\"m\",\"K-SECRET1\":\"two\",\"last\":\"l\"}");
    final JsonNode out = Redactor.redactJson(in, Collections.singletonList("k-secret1"));
    final List<String> keys = new ArrayList<>();
    for (final Iterator<String> it = out.fieldNames(); it.hasNext(); ) {
      keys.add(it.next());
    }
    assertThat(keys).containsExactly("[REDACTED]", "mid", "last");
    assertThat(out.get("[REDACTED]").asText()).isEqualTo("two");
  }

  @Test
  void collidingRedactedKeysInAnErrorBodyKeepTheFirstPositionInRawBody() {
    final ApiException e =
        mapped(
            "{\"k-secret1\":\"one\",\"mid\":\"m\",\"K-SECRET1\":\"two\",\"last\":\"l\"}",
            "k-secret1");
    assertThat(e.rawBody()).isEqualTo("{\"[REDACTED]\":\"two\",\"mid\":\"m\",\"last\":\"l\"}");
  }

  // ---- plus in a link query value redacts in both + and space forms ----

  @Test
  void plusInALinkQueryValueIsRedactedInPlusAndSpaceForms(@TempDir Path dir) {
    final ApiException e =
        linkHostError(
            dir,
            "sig=ab+cd1x",
            Reply.text(403, "a ab+cd1x b ab cd1x c ab%2Bcd1x d"));
    assertThat(e.rawBody()).isEqualTo("a [REDACTED] b [REDACTED] c [REDACTED] d");
    assertThat(e.messages()).containsExactly("a [REDACTED] b [REDACTED] c [REDACTED] d");
  }

  @Test
  void percentEncodedPlusInALinkQueryValueIsRedactedInPlusAndSpaceForms(@TempDir Path dir) {
    final ApiException e =
        linkHostError(
            dir,
            "tok=ef%2Bgh2y",
            Reply.text(403, "a ef+gh2y b ef gh2y c ef%2Bgh2y d EF%2bGH2Y e"));
    assertThat(e.rawBody()).isEqualTo("a [REDACTED] b [REDACTED] c [REDACTED] d [REDACTED] e");
    assertThat(e.getMessage()).doesNotContain("gh2y");
  }

  @Test
  void plusFormsAlsoRedactInAJsonLinkHostError(@TempDir Path dir) {
    final ApiException e =
        linkHostError(
            dir,
            "sig=ab+cd1x",
            Reply.json(
                403, "{\"errors\":[{\"code\":\"c\",\"message\":\"saw ab cd1x and ab+cd1x\"}]}"));
    assertThat(e.messages()).containsExactly("saw [REDACTED] and [REDACTED]");
    assertThat(Arrays.asList(e.rawBody())).noneMatch(s -> s.contains("cd1x"));
  }

  // ---- five forms of each link query value ----

  @Test
  void aMixedEncodedPlusValueIsRedactedInItsFormDecodedForm(@TempDir Path dir) {
    final ApiException e =
        linkHostError(dir, "sig=ab%2Bcd+ef12", Reply.text(403, "bad sig ab+cd ef12"));
    assertThat(e.rawBody()).isEqualTo("bad sig [REDACTED]");
    assertThat(e.messages()).containsExactly("bad sig [REDACTED]");
    assertThat(e.getMessage()).doesNotContain("ef12");
  }

  @Test
  void aMixedEncodedPlusValueIsRedactedInAJsonLinkHostError(@TempDir Path dir) {
    final ApiException e =
        linkHostError(
            dir,
            "sig=ab%2Bcd+ef12",
            Reply.json(403, "{\"errors\":[{\"code\":\"c\",\"message\":\"bad sig ab+cd ef12\"}]}"));
    assertThat(e.messages()).containsExactly("bad sig [REDACTED]");
    assertThat(e.getMessage()).doesNotContain("ef12");
    assertThat(e.rawBody()).doesNotContain("ef12");
  }

  @Test
  void aMixedEncodedPlusValueIsRedactedInAllFiveForms(@TempDir Path dir) {
    final ApiException e =
        linkHostError(
            dir,
            "sig=ab%2Bcd+ef12",
            Reply.text(
                403, "a ab%2Bcd+ef12 b ab+cd+ef12 c ab cd ef12 d ab%2Bcd%2Bef12 e ab+cd ef12 f"));
    assertThat(e.rawBody())
        .isEqualTo(
            "a [REDACTED] b [REDACTED] c [REDACTED] d [REDACTED] e [REDACTED] f");
    assertThat(e.getMessage()).doesNotContain("ef12");
  }

  @Test
  void aMalformedEscapeInALinkQueryValueIsRedactedRawAndLeniently(@TempDir Path dir) {
    final ApiException e =
        linkHostError(
            dir,
            "sig=ab%zzcd12+xy",
            Reply.text(403, "a ab%zzcd12+xy b ab%zzcd12 xy c ab%25zzcd12%2Bxy d"));
    assertThat(e.rawBody()).isEqualTo("a [REDACTED] b [REDACTED] c [REDACTED] d");
    assertThat(e.messages()).containsExactly("a [REDACTED] b [REDACTED] c [REDACTED] d");
    assertThat(e.getMessage()).doesNotContain("cd12");
  }

  @Test
  void aLinkHostBodyOverTheLimitWithNoSeparatorIsKeptAtTheLimit(@TempDir Path dir) {
    final String body = repeat("x", LINK_BODY_LIMIT + 100);
    final ApiException e = linkHostError(dir, "sig=abcd1234efgh", Reply.text(404, body));
    assertThat(e.rawBody()).isEqualTo(repeat("x", LINK_BODY_LIMIT));
  }

  // ---- link query values, raw forms ----

  @Test
  void aPercentDecodedEchoOfAPercentEncodedQueryValueIsRedacted(@TempDir Path dir) {
    final ApiException e =
        linkHostError(dir, "sig=ab%3Dcd%26ef12", Reply.text(404, "bad ab=cd&ef12 end"));
    assertThat(e.rawBody()).isEqualTo("bad [REDACTED] end");
    assertThat(e.messages()).containsExactly("bad [REDACTED] end");
    assertThat(e.getMessage()).doesNotContain("ef12");
  }

  @Test
  void aRawPercentEncodedEchoOfAQueryValueIsRedactedInEitherHexCase(@TempDir Path dir) {
    final ApiException upper =
        linkHostError(dir, "sig=ab%3Dcd%26ef12", Reply.text(404, "bad ab%3Dcd%26ef12 end"));
    assertThat(upper.rawBody()).isEqualTo("bad [REDACTED] end");
    assertThat(upper.messages()).containsExactly("bad [REDACTED] end");
    final ApiException lower =
        linkHostError(dir, "sig=ab%3Dcd%26ef12", Reply.text(404, "bad ab%3dcd%26ef12 end"));
    assertThat(lower.rawBody()).isEqualTo("bad [REDACTED] end");
    assertThat(lower.messages()).containsExactly("bad [REDACTED] end");
  }

  @Test
  void aLiteralPlusInARawQueryValueIsRedactedInPlusSpaceAndPercentEncodedEchoes(@TempDir Path dir) {
    final ApiException e =
        linkHostError(
            dir,
            "t=xy+zz+1234",
            Reply.text(404, "a xy+zz+1234 b xy zz 1234 c xy%2Bzz%2B1234 d"));
    assertThat(e.rawBody()).isEqualTo("a [REDACTED] b [REDACTED] c [REDACTED] d");
    assertThat(e.messages()).containsExactly("a [REDACTED] b [REDACTED] c [REDACTED] d");
  }

  @Test
  void aMalformedEscapeIsRedactedWhenOnlyTheRawFormIsEchoed(@TempDir Path dir) {
    final ApiException e =
        linkHostError(dir, "sig=ab%zzcd12", Reply.text(404, "bad ab%zzcd12 end"));
    assertThat(e.rawBody()).isEqualTo("bad [REDACTED] end");
    assertThat(e.messages()).containsExactly("bad [REDACTED] end");
  }

  @Test
  void aTruncatedEscapeAtTheEndOfAQueryValueIsRedactedWhenEchoedRaw(@TempDir Path dir) {
    final ApiException e =
        linkHostError(dir, "sig=abcd%4", Reply.text(404, "bad abcd%4 end"));
    assertThat(e.rawBody()).isEqualTo("bad [REDACTED] end");
    assertThat(e.messages()).containsExactly("bad [REDACTED] end");
  }

  @Test
  void aValidEscapeAtTheEndOfAQueryValueIsRedactedDecodedAndRaw(@TempDir Path dir) {
    final ApiException e =
        linkHostError(dir, "sig=abcd%41", Reply.text(404, "bad abcdA and abcd%41 end"));
    assertThat(e.rawBody()).isEqualTo("bad [REDACTED] and [REDACTED] end");
    assertThat(e.messages()).containsExactly("bad [REDACTED] and [REDACTED] end");
  }
}
