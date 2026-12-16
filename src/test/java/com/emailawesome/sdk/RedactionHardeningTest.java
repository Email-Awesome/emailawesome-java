package com.emailawesome.sdk;

import static org.assertj.core.api.Assertions.assertThat;

import com.emailawesome.sdk.StubServer.Reply;
import com.emailawesome.sdk.errors.ApiException;
import com.emailawesome.sdk.model.Callback;
import com.emailawesome.sdk.model.CreateValidationRequest;
import com.emailawesome.sdk.model.EmailAddressStatus;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Cross-SDK decisions for the follow-ups: case-insensitive
 * secret matching, percent-encoded API key, code-point under-4 skip, no secret matches inside the
 * inserted placeholders, {@code messages} fallback, surrogate-safe cap, iterative deep JSON, honest
 * OPS accounting, and redaction of the download link's query values.
 */
class RedactionHardeningTest {

  private static final List<String> NO_SECRETS = Collections.emptyList();
  private static final String EMOJI = "😀";

  @BeforeEach
  void opsOn() {
    OpsHook.enable();
  }

  @AfterEach
  void opsOff() {
    OpsHook.disable();
  }

  private static String repeat(String s, int n) {
    final StringBuilder b = new StringBuilder(s.length() * n);
    for (int i = 0; i < n; i++) {
      b.append(s);
    }
    return b.toString();
  }

  private static ApiException failWithKey(String apiKey, Reply reply) {
    try (StubServer server = new StubServer();
        EmailAwesomeClient client =
            EmailAwesomeClient.builder()
                .apiKey(apiKey)
                .baseUrl(server.baseUrl())
                .sleeper(m -> {})
                .jitter(() -> 0)
                .build()) {
      server.enqueue(reply);
      try {
        client
            .validations()
            .create(
                CreateValidationRequest.builder()
                    .email("sent@sent.test")
                    .callback(Callback.builder().url("https://hooks.example.com/cb").build())
                    .build());
      } catch (ApiException e) {
        return e;
      }
      throw new AssertionError("expected ApiException");
    }
  }

  private static ErrorMapper mapper() {
    return new ErrorMapper(new Redactor("ea_test_key_123"));
  }

  // ---- 1. case-insensitive secret matching ----

  @Test
  void secretMatchingIsCaseInsensitive() {
    final List<String> secrets = Collections.singletonList("Key-Secret-9f3a");
    assertThat(Redactor.redactText("saw KEY-SECRET-9F3A here", secrets))
        .isEqualTo("saw [REDACTED] here");
    assertThat(Redactor.redactText("saw key-secret-9f3a here", secrets))
        .isEqualTo("saw [REDACTED] here");
    assertThat(Redactor.redactText("saw kEy-SeCrEt-9F3a here", secrets))
        .isEqualTo("saw [REDACTED] here");
  }

  @Test
  void caseInsensitiveMatchingAlsoCoversNonAsciiLetters() {
    final List<String> secrets = Collections.singletonList("Café-7f3a9c");
    assertThat(Redactor.redactText("saw CAFÉ-7F3A9C here", secrets))
        .isEqualTo("saw [REDACTED] here");
  }

  @Test
  void caseInsensitiveMatchEndToEndInPlainTextAndJson() {
    final ApiException text = failWithKey("ea_Key_SECRET_123456", Reply.text(400, "bad EA_KEY_secret_123456!"));
    assertThat(text.getMessage()).isEqualTo("HTTP 400: bad [REDACTED]!");
    assertThat(text.messages()).containsExactly("bad [REDACTED]!");
    assertThat(text.rawBody()).isEqualTo("bad [REDACTED]!");
    final ApiException json =
        failWithKey(
            "ea_Key_SECRET_123456",
            Reply.json(400, "{\"errors\":[{\"code\":\"c\",\"message\":\"bad EA_KEY_secret_123456\"}]}"));
    assertThat(json.getMessage()).isEqualTo("HTTP 400: bad [REDACTED]");
    assertThat(json.messages()).containsExactly("bad [REDACTED]");
    assertThat(json.rawBody()).isEqualTo("{\"errors\":[{\"code\":\"c\",\"message\":\"bad [REDACTED]\"}]}");
  }

  // ---- 2. the API key is also matched in its percent-encoded form ----

  @Test
  void percentEncodedApiKeyIsRedactedInPlainTextAndJson() {
    // '/' '+' '=' encode to %2F %2B %3D
    final String key = "ea/key+SECRET=value99";
    final ApiException text = failWithKey(key, Reply.text(400, "GET /x?k=ea%2Fkey%2BSECRET%3Dvalue99 failed"));
    assertThat(text.getMessage()).isEqualTo("HTTP 400: GET /x?k=[REDACTED] failed");
    assertThat(text.messages()).containsExactly("GET /x?k=[REDACTED] failed");
    assertThat(text.rawBody()).isEqualTo("GET /x?k=[REDACTED] failed");
    final ApiException json =
        failWithKey(
            key,
            Reply.json(
                400,
                "{\"errors\":[{\"code\":\"c\",\"message\":\"url ea%2Fkey%2BSECRET%3Dvalue99 failed\"}]}"));
    assertThat(json.getMessage()).isEqualTo("HTTP 400: url [REDACTED] failed");
    assertThat(json.messages()).containsExactly("url [REDACTED] failed");
    assertThat(json.rawBody())
        .isEqualTo("{\"errors\":[{\"code\":\"c\",\"message\":\"url [REDACTED] failed\"}]}");
  }

  @Test
  void percentEncodedApiKeyUsesTheEncodeUriComponentSafeSet() {
    // unescaped: A-Z a-z 0-9 - _ . ! ~ * ' ( ); everything else UTF-8 %XX (API keys are visible ASCII,
    // so no space or non-ASCII here; Java's URLEncoder would wrongly escape ! ' ( ) ~)
    final String key = "ea!k~e*y'(s)-_.SECRET#x/y:z";
    final String encoded = "ea!k~e*y'(s)-_.SECRET%23x%2Fy%3Az";
    final ApiException upper = failWithKey(key, Reply.text(400, "k=" + encoded + " end"));
    assertThat(upper.rawBody()).isEqualTo("k=[REDACTED] end");
    final ApiException lower =
        failWithKey(key, Reply.text(400, "k=" + encoded.replace("%2F", "%2f").replace("%3A", "%3a") + " end"));
    assertThat(lower.rawBody()).isEqualTo("k=[REDACTED] end");
  }

  @Test
  void percentEncodedApiKeyWithLowerCaseHexIsRedacted() {
    final ApiException e =
        failWithKey("ea/key+SECRET=value99", Reply.text(400, "k=ea%2fkey%2bSECRET%3dvalue99 end"));
    assertThat(e.rawBody()).isEqualTo("k=[REDACTED] end");
  }

  @Test
  void rawApiKeyStillRedactedAsGuard() {
    final ApiException e =
        failWithKey("ea/key+SECRET=value99", Reply.text(400, "k=ea/key+SECRET=value99 end"));
    assertThat(e.rawBody()).isEqualTo("k=[REDACTED] end");
  }

  // ---- 3. under-4 skip counts code points ----

  @Test
  void twoEmojiSecretIsSkippedBecauseItIsTwoCodePoints() {
    final String body = "saw " + EMOJI + EMOJI + " here";
    assertThat(Redactor.redactText(body, Collections.singletonList(EMOJI + EMOJI))).isEqualTo(body);
  }

  @Test
  void threeEmojiSecretIsSkipped() {
    final String body = "saw " + repeat(EMOJI, 3) + " here";
    assertThat(Redactor.redactText(body, Collections.singletonList(repeat(EMOJI, 3)))).isEqualTo(body);
  }

  @Test
  void fourEmojiSecretIsRedacted() {
    assertThat(
            Redactor.redactText(
                "saw " + repeat(EMOJI, 4) + " here", Collections.singletonList(repeat(EMOJI, 4))))
        .isEqualTo("saw [REDACTED] here");
  }

  @Test
  void secretOfThreeBmpCharactersIsSkippedAndFourIsRedactedAsGuard() {
    assertThat(Redactor.redactText("saw abc here", Collections.singletonList("abc"))).isEqualTo("saw abc here");
    assertThat(Redactor.redactText("saw abcd here", Collections.singletonList("abcd")))
        .isEqualTo("saw [REDACTED] here");
  }

  // ---- 4. a secret is never matched inside an inserted placeholder ----

  @Test
  void secretEqualToPlaceholderWordDoesNotCorruptEmailPlaceholder() {
    assertThat(Redactor.redactText("contact a@x.com now", Collections.singletonList("EMAIL")))
        .isEqualTo("contact [EMAIL] now");
    assertThat(Redactor.redactText("contact a@x.com now", Collections.singletonList("email")))
        .isEqualTo("contact [EMAIL] now");
  }

  @Test
  void secretMatchingPartOfPlaceholderDoesNotCorruptIt() {
    assertThat(Redactor.redactText("contact a@x.com now", Collections.singletonList("AIL]")))
        .isEqualTo("contact [EMAIL] now");
    assertThat(Redactor.redactText("contact a@x.com now", Collections.singletonList("[EMAI")))
        .isEqualTo("contact [EMAIL] now");
  }

  @Test
  void secretsStillMatchNextToAnEmailPlaceholder() {
    assertThat(
            Redactor.redactText(
                "a@x.com secret-value", Collections.singletonList("secret-value")))
        .isEqualTo("[EMAIL] [REDACTED]");
  }

  @Test
  void secretEqualToRedactedWordIsNotMatchedInsideRedactedPlaceholder() {
    // guard: replacing "secret-value" inserts [REDACTED]; "REDACTED" must not re-match inside it
    assertThat(
            Redactor.redactText("secret-value", Arrays.asList("secret-value", "REDACTED")))
        .isEqualTo("[REDACTED]");
    assertThat(
            Redactor.redactText("secret-value", Arrays.asList("REDACTED", "secret-value")))
        .isEqualTo("[REDACTED]");
  }

  // ---- 5. messages fallback (guards: the current mapping already does this) ----

  @Test
  void messagesFallBackToTopLevelMessageWhenNoErrorHasANonEmptyMessage() {
    final ApiException e =
        mapper()
            .map(
                400,
                "{\"errors\":[{\"code\":\"c\"},{\"message\":\"\"},{\"message\":7}],\"message\":\"top level\"}",
                null);
    assertThat(e.getMessage()).isEqualTo("HTTP 400: top level");
    assertThat(e.messages()).containsExactly("top level");
  }

  @Test
  void messagesFallBackToTopLevelMessageWhenErrorsIsEmpty() {
    final ApiException e = mapper().map(400, "{\"errors\":[],\"message\":\"top level\"}", null);
    assertThat(e.getMessage()).isEqualTo("HTTP 400: top level");
    assertThat(e.messages()).containsExactly("top level");
  }

  @Test
  void laterNonEmptyErrorMessagesAreListedAndTopLevelMessageGivesTheMessageText() {
    final ApiException e =
        mapper()
            .map(
                400,
                "{\"errors\":[{\"code\":\"c\"},{\"message\":\"second\"}],\"message\":\"top level\"}",
                null);
    assertThat(e.getMessage()).isEqualTo("HTTP 400: top level");
    assertThat(e.messages()).containsExactly("second");
  }

  @Test
  void noMessageAnywhereGivesJustTheStatusAndEmptyMessages() {
    final ApiException e = mapper().map(400, "{\"errors\":[{\"code\":\"c\"}],\"message\":\"\"}", null);
    assertThat(e.getMessage()).isEqualTo("HTTP 400");
    assertThat(e.messages()).isEmpty();
  }

  // ---- 6. the cap never splits a surrogate pair ----

  @Test
  void capDropsAWholePairStraddlingTheLimit() {
    final String s = repeat("a", Redactor.MAX_INSPECTED_CHARS - 1) + EMOJI + "tail";
    assertThat(Redactor.cap(s)).isEqualTo(repeat("a", Redactor.MAX_INSPECTED_CHARS - 1));
  }

  @Test
  void capKeepsAPairThatEndsExactlyAtTheLimit() {
    final String s = repeat("a", Redactor.MAX_INSPECTED_CHARS - 2) + EMOJI + "tail";
    assertThat(Redactor.cap(s)).isEqualTo(repeat("a", Redactor.MAX_INSPECTED_CHARS - 2) + EMOJI);
  }

  @Test
  void capLeavesShortAndExactLimitStringsUnchangedAsGuard() {
    final String exact = repeat("a", Redactor.MAX_INSPECTED_CHARS);
    assertThat(Redactor.cap(exact)).isEqualTo(exact);
    assertThat(Redactor.cap("short")).isEqualTo("short");
  }

  @Test
  void plainTextBodyIsCappedWithoutSplittingAPair() {
    final String keep = repeat("a", Redactor.MAX_INSPECTED_CHARS - 1);
    final ApiException e = mapper().map(400, keep + EMOJI + "tail", null);
    assertThat(e.rawBody()).isEqualTo(keep);
    assertThat(e.getMessage()).isEqualTo("HTTP 400: " + keep);
    assertThat(e.messages()).containsExactly(keep);
  }

  @Test
  void jsonMessageIsCappedWithoutSplittingAPair() {
    final String keep = repeat("a", Redactor.MAX_INSPECTED_CHARS - 1);
    final ApiException e =
        mapper().map(400, "{\"errors\":[{\"code\":\"c\",\"message\":\"" + keep + EMOJI + "tail\"}]}", null);
    assertThat(e.getMessage()).isEqualTo("HTTP 400: " + keep);
    assertThat(e.messages()).containsExactly(keep);
  }

  // ---- 7. deep JSON ----

  /** Runs on a thread with a small stack so recursion over 900 levels would overflow. */
  private static <T> T onSmallStack(Supplier<T> work) throws Throwable {
    final AtomicReference<T> result = new AtomicReference<>();
    final AtomicReference<Throwable> error = new AtomicReference<>();
    final Thread t =
        new Thread(
            null,
            () -> {
              try {
                result.set(work.get());
              } catch (Throwable e) {
                error.set(e);
              }
            },
            "deep-json",
            64 * 1024);
    t.start();
    t.join();
    if (error.get() != null) {
      throw error.get();
    }
    return result.get();
  }

  private static final String LONG_TAIL = repeat("z", 70_000);

  @Test
  void shallowJsonIsMappedOnTheSmallStackAsGuard() throws Throwable {
    final ApiException e = onSmallStack(() -> mapper().map(400, "[[\"u a@b.com\"]]", null));
    assertThat(e.rawBody()).isEqualTo("[[\"u [EMAIL]\"]]");
  }

  @Test
  void deeplyNestedArraysAreRedactedWithoutStackOverflowOrTruncation() throws Throwable {
    final int depth = 900;
    final String open = repeat("[", depth);
    final String close = repeat("]", depth);
    final String body = open + "\"u a@b.com " + LONG_TAIL + "\"" + close;
    final ApiException e = onSmallStack(() -> mapper().map(400, body, null));
    assertThat(e.rawBody()).isEqualTo(open + "\"u [EMAIL] " + LONG_TAIL + "\"" + close);
    assertThat(e.rawBody().length()).isGreaterThan(Redactor.MAX_INSPECTED_CHARS);
    assertThat(e.getMessage()).isEqualTo("HTTP 400");
    assertThat(e.messages()).isEmpty();
  }

  @Test
  void deeplyNestedObjectsAreRedactedWithoutStackOverflowOrTruncation() throws Throwable {
    final int depth = 900;
    final String open = repeat("{\"k\":", depth);
    final String close = repeat("}", depth);
    final String body = open + "\"u a@b.com " + LONG_TAIL + "\"" + close;
    final ApiException e = onSmallStack(() -> mapper().map(400, body, null));
    assertThat(e.rawBody()).isEqualTo(open + "\"u [EMAIL] " + LONG_TAIL + "\"" + close);
    assertThat(e.rawBody().length()).isGreaterThan(Redactor.MAX_INSPECTED_CHARS);
  }

  @Test
  void deeplyNestedRedactJsonDirectlyDoesNotOverflow() throws Throwable {
    final int depth = 900;
    final String body = repeat("[", depth) + "\"u a@b.com\"" + repeat("]", depth);
    final com.fasterxml.jackson.databind.JsonNode tree = ErrorMapper.MAPPER.readTree(body);
    final com.fasterxml.jackson.databind.JsonNode out =
        onSmallStack(() -> Redactor.redactJson(tree, NO_SECRETS));
    com.fasterxml.jackson.databind.JsonNode cursor = out;
    int seen = 0;
    while (cursor.isArray()) {
      cursor = cursor.get(0);
      seen++;
    }
    assertThat(seen).isEqualTo(depth); // containers in the body
    assertThat(cursor.asText()).isEqualTo("u [EMAIL]");
  }

  @Test
  void bodyOverTheNestingLimitFallsBackToPlainText() {
    final int depth = 1100;
    final String body = repeat("[", depth) + "\"a@b.com\"" + repeat("]", depth);
    final ApiException e = mapper().map(400, body, null);
    final String want = repeat("[", depth) + "[EMAIL]" + repeat("]", depth);
    assertThat(e.rawBody()).isEqualTo(want);
    assertThat(e.getMessage()).isEqualTo("HTTP 400: " + want);
    assertThat(e.messages()).containsExactly(want);
  }

  // ---- 8. OPS counts secret replacement; linear with secrets; forms built once ----

  private static long ops(String s, List<String> secrets) {
    Redactor.OPS.reset();
    Redactor.redactText(s, secrets);
    return Redactor.OPS.sum();
  }

  @Test
  void secretReplacementIsCountedInOps() {
    final String text = repeat("pad secret-value-1 ", 2000);
    final long without = ops(text, NO_SECRETS);
    final long with = ops(text, Arrays.asList("secret-value-1", "other-secret-2"));
    assertThat(with - without).isGreaterThanOrEqualTo(text.length());
  }

  @Test
  void linearityBoundsHoldWithSecretsPresent() {
    final List<String> secrets = Arrays.asList("secret-value-1", repeat("a", 49) + "b", "Éclair-9z");
    final String[] unit = {"pad secret-value-1 ", "a", "SECRET-VALUE-1 éclair-9z "};
    for (final String u : unit) {
      final String full = repeat(u, 8000);
      final String half = repeat(u, 4000);
      final long nFull = ops(full, secrets);
      final long nHalf = ops(half, secrets);
      assertThat(nHalf).isGreaterThan(0);
      assertThat(nFull).isLessThanOrEqualTo(64L * full.length());
      assertThat((double) nFull / nHalf).isLessThanOrEqualTo(2.2);
    }
  }

  @Test
  void secretFormsAreBuiltOncePerRedactorNotPerString() {
    final String secret = repeat("k", 1000) + "-secret";
    final Redactor redactor = new Redactor("ea_test_key_123").withSecrets(Collections.singletonList(secret));
    final StringBuilder body = new StringBuilder("{\"errors\":[");
    for (int i = 0; i < 2000; i++) {
      body.append(i == 0 ? "" : ",").append("{\"code\":\"c\",\"message\":\"ab\"}");
    }
    body.append("]}");
    final ErrorMapper mapper = new ErrorMapper(redactor);
    Redactor.OPS.reset();
    mapper.map(400, body.toString(), null, false, redactor);
    final long used = Redactor.OPS.sum();
    // a per-string rebuild of the three forms costs several thousand operations per string
    assertThat(used).isLessThanOrEqualTo(64L * (body.length() + secret.length()));
  }

  // ---- 9. link-host errors ----

  @Test
  void linkHostErrorRedactsTheLinksQueryValues(@TempDir Path dir) {
    try (StubServer api = new StubServer();
        StubServer linkHost = new StubServer();
        EmailAwesomeClient client =
            EmailAwesomeClient.builder()
                .apiKey("ea_test_key_123")
                .baseUrl(api.baseUrl())
                .sleeper(m -> {})
                .jitter(() -> 0)
                .build()) {
      final String link =
          linkHost.baseUrl() + "/f?X-Amz-Signature=abcd1234efgh&X-Amz-Credential=tok_9f8e7d6c&X-Amz-Expires=300";
      api.enqueue(Reply.json(201, "{\"id\":\"e-1\",\"download_link\":\"" + link + "\"}"));
      linkHost.enqueue(
          Reply.text(403, "bad signature abcd1234efgh for tok_9f8e7d6c, expires 300 (path /f)"));
      final Path dest = dir.resolve("out.csv");
      final ApiException e =
          catchApi(
              () ->
                  client
                      .lists()
                      .download("l-1", dest, new LinkedHashSet<>(Collections.singleton(EmailAddressStatus.VALID))));
      final String want = "bad signature [REDACTED] for [REDACTED], expires 300 (path /f)";
      assertThat(e.getMessage()).isEqualTo("download link rejected (expired or invalid)");
      assertThat(e.getMessage()).doesNotContain("abcd1234efgh", "tok_9f8e7d6c", "300");
      assertThat(e.toString()).endsWith("download link rejected (expired or invalid)");
      assertThat(e.messages()).containsExactly(want);
      assertThat(e.rawBody()).isEqualTo(want);
    }
  }

  @Test
  void linkHostJsonErrorRedactsTheLinksQueryValues(@TempDir Path dir) {
    try (StubServer api = new StubServer();
        StubServer linkHost = new StubServer();
        EmailAwesomeClient client =
            EmailAwesomeClient.builder()
                .apiKey("ea_test_key_123")
                .baseUrl(api.baseUrl())
                .sleeper(m -> {})
                .jitter(() -> 0)
                .build()) {
      final String link = linkHost.baseUrl() + "/f?X-Amz-Signature=abcd1234efgh";
      api.enqueue(Reply.json(201, "{\"id\":\"e-1\",\"download_link\":\"" + link + "\"}"));
      linkHost.enqueue(
          Reply.json(403, "{\"errors\":[{\"code\":\"c\",\"message\":\"signature abcd1234efgh invalid\"}]}"));
      final ApiException e = catchApi(() -> client.lists().download("l-1", dir.resolve("o.csv"), null));
      assertThat(e.getMessage()).isEqualTo("download link rejected (expired or invalid)");
      assertThat(e.getMessage()).doesNotContain("abcd1234efgh");
      assertThat(e.messages()).containsExactly("signature [REDACTED] invalid");
      assertThat(e.rawBody())
          .isEqualTo("{\"errors\":[{\"code\":\"c\",\"message\":\"signature [REDACTED] invalid\"}]}");
    }
  }

  @Test
  void linkHostErrorBodyReadIsCappedAt64KiB(@TempDir Path dir) {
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
              201, "{\"id\":\"e-1\",\"download_link\":\"" + linkHost.baseUrl() + "/f?sig=abcd1234efgh\"}"));
      // 40,000 two-byte characters = 80,000 bytes; only the first 65,536 bytes (32,768 chars) are read
      linkHost.enqueue(Reply.text(403, repeat("é", 40_000)));
      final ApiException e = catchApi(() -> client.lists().download("l-1", dir.resolve("o.csv"), null));
      assertThat(e.rawBody()).isEqualTo(repeat("é", 32_768));
    }
  }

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
      return catchApi(() -> client.lists().download("l-1", dir.resolve("o.csv"), null));
    }
  }

  private static final String CRED_QUERY = "X-Amz-Credential=AKIA%2F20261124%2Fus-east-1%2Fs3";
  private static final String TOKEN_QUERY = "X-Amz-Security-Token=ab%2Bcd%3Defgh";

  @Test
  void linkHostPlainTextEchoOfDecodedValueIsRedacted(@TempDir Path dir) {
    final ApiException e =
        linkHostError(dir, CRED_QUERY, Reply.text(403, "bad credential AKIA/20261124/us-east-1/s3 here"));
    final String want = "bad credential [REDACTED] here";
    assertThat(e.getMessage()).isEqualTo("download link rejected (expired or invalid)");
    assertThat(e.getMessage()).doesNotContain("AKIA", "20261124", "us-east-1");
    assertThat(e.messages()).containsExactly(want);
    assertThat(e.rawBody()).isEqualTo(want);
  }

  @Test
  void linkHostJsonEchoOfDecodedValueIsRedacted(@TempDir Path dir) {
    final ApiException e =
        linkHostError(
            dir,
            CRED_QUERY,
            Reply.json(
                403,
                "{\"errors\":[{\"code\":\"c\",\"message\":\"bad AKIA/20261124/us-east-1/s3 here\"}]}"));
    assertThat(e.getMessage()).isEqualTo("download link rejected (expired or invalid)");
    assertThat(e.getMessage()).doesNotContain("AKIA", "20261124", "us-east-1");
    assertThat(e.messages()).containsExactly("bad [REDACTED] here");
    assertThat(e.rawBody())
        .isEqualTo("{\"errors\":[{\"code\":\"c\",\"message\":\"bad [REDACTED] here\"}]}");
  }

  @Test
  void linkHostDecodedValueKeepsPlusAsPlus(@TempDir Path dir) {
    final ApiException e =
        linkHostError(dir, TOKEN_QUERY, Reply.text(403, "token ab+cd=efgh rejected"));
    final String want = "token [REDACTED] rejected";
    assertThat(e.getMessage()).isEqualTo("download link rejected (expired or invalid)");
    assertThat(e.getMessage()).doesNotContain("ab+cd", "efgh", "ab%2Bcd");
    assertThat(e.messages()).containsExactly(want);
    assertThat(e.rawBody()).isEqualTo(want);
  }

  @Test
  void linkHostRawPercentEncodedEchoIsStillRedacted(@TempDir Path dir) {
    final ApiException e =
        linkHostError(
            dir,
            TOKEN_QUERY + "&" + CRED_QUERY,
            Reply.text(403, "saw ab%2Bcd%3Defgh and AKIA%2F20261124%2Fus-east-1%2Fs3 end"));
    final String want = "saw [REDACTED] and [REDACTED] end";
    assertThat(e.getMessage()).isEqualTo("download link rejected (expired or invalid)");
    assertThat(e.getMessage())
        .doesNotContain("ab+cd", "efgh", "ab%2Bcd", "AKIA", "20261124", "us-east-1");
    assertThat(e.messages()).containsExactly(want);
    assertThat(e.rawBody()).isEqualTo(want);
  }

  private static ApiException catchApi(Runnable r) {
    try {
      r.run();
    } catch (ApiException e) {
      return e;
    }
    throw new AssertionError("expected ApiException");
  }

  // ---- hardening ----

  private static ApiException failWithHeader(String headerValue, Reply reply) {
    try (StubServer server = new StubServer();
        EmailAwesomeClient client =
            EmailAwesomeClient.builder()
                .apiKey("ea_test_key_123")
                .baseUrl(server.baseUrl())
                .sleeper(m -> {})
                .jitter(() -> 0)
                .build()) {
      server.enqueue(reply);
      try {
        client
            .validations()
            .create(
                CreateValidationRequest.builder()
                    .email("sent@sent.test")
                    .callback(
                        Callback.builder()
                            .url("https://hooks.example.com/cb")
                            .headers(Collections.singletonMap("X-Secret", headerValue))
                            .build())
                    .build());
      } catch (ApiException e) {
        return e;
      }
      throw new AssertionError("expected ApiException");
    }
  }

  @Test
  void twoEmojiHeaderValueEndToEndWithARealSecretIsNotRedacted() {
    final String body = "saw " + EMOJI + EMOJI + " here";
    final ApiException e = failWithHeader(EMOJI + EMOJI, Reply.text(400, body));
    assertThat(e.rawBody()).isEqualTo(body);
    assertThat(e.getMessage()).isEqualTo("HTTP 400: " + body);
    assertThat(e.messages()).containsExactly(body);
  }

  @Test
  void fourEmojiHeaderValueEndToEndIsRedactedAsGuard() {
    final String secret = repeat(EMOJI, 4);
    final ApiException e = failWithHeader(secret, Reply.text(400, "saw " + secret + " here"));
    assertThat(e.rawBody()).isEqualTo("saw [REDACTED] here");
    assertThat(e.getMessage()).isEqualTo("HTTP 400: saw [REDACTED] here");
  }

  @Test
  void twoEmojiPlusTwoLettersHeaderValueIsFourCodePointsAndRedacted() {
    final ApiException e =
        failWithHeader(EMOJI + EMOJI + "ab", Reply.text(400, "saw " + EMOJI + EMOJI + "ab here"));
    assertThat(e.rawBody()).isEqualTo("saw [REDACTED] here");
  }

  @Test
  void linkHostBodyOverTheCapKeepsTheStartMarkerAndDropsTheFinalPartialToken(@TempDir Path dir) {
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
              "{\"id\":\"e-1\",\"download_link\":\""
                  + linkHost.baseUrl()
                  + "/f?sig=abcd1234efgh\"}"));
      // 80,000 bytes of two-byte characters after a start marker: the read stops at 65,536 bytes
      linkHost.enqueue(Reply.text(403, "MARKER-LINKHOST " + repeat("é", 40_000)));
      final ApiException e = catchApi(() -> client.lists().download("l-1", dir.resolve("o.csv"), null));
      assertThat(e.rawBody()).isEqualTo("MARKER-LINKHOST ");
      assertThat(e.messages()).containsExactly("MARKER-LINKHOST ");
    }
  }

  @Test
  void linkHostBodyOverTheCapKeepsEveryCompleteTokenBeforeTheCut(@TempDir Path dir) {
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
              "{\"id\":\"e-1\",\"download_link\":\""
                  + linkHost.baseUrl()
                  + "/f?sig=abcd1234efgh\"}"));
      linkHost.enqueue(Reply.text(403, "MARKER-LINKHOST " + repeat("ab ", 30_000)));
      final ApiException e = catchApi(() -> client.lists().download("l-1", dir.resolve("o.csv"), null));
      // 16 + 3 * 21_840 = 65_536: the last complete "ab " token that fits within the cap
      assertThat(e.rawBody()).isEqualTo("MARKER-LINKHOST " + repeat("ab ", 21_840));
    }
  }

  // ---- exact-case placeholder protection ----

  @Test
  void aLookalikeLowercaseEmailPlaceholderIsOrdinaryTextSoASecretInsideIsRedacted() {
    assertThat(Redactor.redactText("a [email] b", Collections.singletonList("mail")))
        .isEqualTo("a [e[REDACTED]] b");
    assertThat(Redactor.redactText("a [email] b", Collections.singletonList("MAIL")))
        .isEqualTo("a [e[REDACTED]] b");
    assertThat(Redactor.redactText("a [email] b", Collections.singletonList("emai")))
        .isEqualTo("a [[REDACTED]l] b");
  }

  @Test
  void aLookalikeMixedCaseRedactedPlaceholderIsOrdinaryTextSoASecretInsideIsRedacted() {
    assertThat(Redactor.redactText("a [Redacted] b", Collections.singletonList("redacted")))
        .isEqualTo("a [[REDACTED]] b");
    assertThat(Redactor.redactText("a [Redacted] b", Collections.singletonList("REDACTED")))
        .isEqualTo("a [[REDACTED]] b");
    assertThat(Redactor.redactText("a [Redacted] b", Collections.singletonList("edact")))
        .isEqualTo("a [R[REDACTED]ed] b");
  }

  @Test
  void theExactUpperCasePlaceholdersAreNeverTouchedBySecrets() {
    for (final String secret : new String[] {"mail", "MAIL", "emai"}) {
      assertThat(Redactor.redactText("a [EMAIL] b", Collections.singletonList(secret)))
          .isEqualTo("a [EMAIL] b");
    }
    for (final String secret : new String[] {"redacted", "REDACTED", "edact"}) {
      assertThat(Redactor.redactText("a [REDACTED] b", Collections.singletonList(secret)))
          .isEqualTo("a [REDACTED] b");
    }
  }

  @Test
  void aSecretEqualToThePlaceholderTextRedactsOutsideBracketsAndInALookalike() {
    assertThat(Redactor.redactText("redacted [Redacted]", Collections.singletonList("redacted")))
        .isEqualTo("[REDACTED] [[REDACTED]]");
  }

  // ---- dotted capital I keeps indices aligned ----

  @Test
  void aSecretAfterSeveralDottedCapitalIsIsRedactedAtTheRightPlace() {
    assertThat(Redactor.redactText("\u0130\u0130\u0130 abcd-secret tail", Collections.singletonList("abcd-secret")))
        .isEqualTo("\u0130\u0130\u0130 [REDACTED] tail");
  }

  // ---- token rule step 5, adjacent email spans ----

  @Test
  void adjacentEmailTokensSeparatedByASeparatorStayTwoPlaceholders() {
    assertThat(Redactor.redactText("a@b.com c@d.com", NO_SECRETS)).isEqualTo("[EMAIL] [EMAIL]");
    assertThat(Redactor.redactText("\"a b\"@x.com \"c d\"@y.com", NO_SECRETS))
        .isEqualTo("[EMAIL] [EMAIL]");
  }

  @Test
  void emailSpansSharingATokenMergeIntoOnePlaceholder() {
    // the second quoted local part looks back over a token that belongs to the first span
    assertThat(Redactor.redactText("\"a b\"@x.com c\"@y.com", NO_SECRETS)).isEqualTo("[EMAIL]");
  }

  @Test
  void twoEmailsJoinedByACommaAreOneTokenAndOnePlaceholder() {
    assertThat(Redactor.redactText("a@b.com,c@d.com", NO_SECRETS)).isEqualTo("[EMAIL]");
  }
}
