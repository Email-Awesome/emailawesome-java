package com.emailawesome.sdk;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.DynamicTest.dynamicTest;

import com.emailawesome.sdk.StubServer.Reply;
import com.emailawesome.sdk.errors.ApiException;
import com.emailawesome.sdk.errors.DuplicateListUploadException;
import com.emailawesome.sdk.model.Callback;
import com.emailawesome.sdk.model.CreateValidationRequest;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

/**
 * Email token rule run
 * against the shared corpus {@code src/test/resources/contracts/redaction-cases.json} (vendored
 * byte-for-byte from the API repo; test resources are not shipped in the jar).
 *
 * <p>Package-private entry points the implementation must add to {@code com.emailawesome.sdk.Redactor} (and use
 * from {@link ErrorMapper} for every message, code, request id, raw body and 409 field):
 *
 * <ul>
 *   <li>{@code static String redactText(String text, List<String> secrets)}: decode {@code \}{@code
 *       uXXXX} (single pass), NFC, token-v1 email redaction, then the secrets (longest first,
 *       values shorter than 4 chars skipped) replaced by {@code [REDACTED]}. Never parses JSON. No
 *       truncation here.
 *   <li>{@code static JsonNode redactJson(JsonNode value, List<String> secrets)}: decoded-JSON
 *       entry; every string value and every object key goes through {@code redactText}; colliding
 *       keys: the later key in document order wins; non-strings untouched. Returns a new tree.
 *   <li>{@code static final java.util.concurrent.atomic.LongAdder OPS}: test hook. The redactor
 *       adds 1 for every character or token it visits (any constant-cost step is fine, but the
 *       count must be proportional to work done, never skipped).
 * </ul>
 *
 * <p>Linear time is asserted without wall clock: each generated case is run at N and N/2
 * repetitions and the operation count must grow by at most 2.2x (a quadratic redactor gives about
 * 4x), plus an absolute ceiling of 64 operations per input character.
 */
class RedactionCorpusTest {

  private static final int LIMIT = 64 * 1024 * 1024;
  private static final ObjectMapper MAPPER =
      new ObjectMapper(
          com.fasterxml.jackson.core.JsonFactory.builder()
              .streamReadConstraints(
                  com.fasterxml.jackson.core.StreamReadConstraints.builder()
                      .maxNameLength(LIMIT)
                      .maxStringLength(LIMIT)
                      .maxDocumentLength(LIMIT)
                      .build())
              .build());
  private static final List<String> NO_SECRETS = Collections.emptyList();
  private static final JsonNode CORPUS = load();

  /** SHA-256 of the vendored corpus (identical to the shared corpus). */
  private static final String CORPUS_SHA256 =
      "5eed5f86f6a573dc8933c9f3dc58ac4b90cddd8845464451b33def88a5fbb986";

  /**
   * Hang guard only, not a performance assertion: generous so a slow CI machine never trips it, but
   * a redactor that never returns fails the case instead of stalling the build. Linearity is
   * asserted through the operation count.
   */
  private static final Duration HANG_GUARD = Duration.ofSeconds(60);

  private static void guarded(Executable body) {
    assertTimeoutPreemptively(HANG_GUARD, body);
  }

  private static JsonNode load() {
    try (InputStream in =
        RedactionCorpusTest.class.getResourceAsStream("/contracts/redaction-cases.json")) {
      return MAPPER.readTree(in);
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  private static List<JsonNode> cases() {
    final List<JsonNode> out = new ArrayList<>();
    CORPUS.get("cases").forEach(out::add);
    return out;
  }

  private static String expand(JsonNode g, int times) {
    final StringBuilder sb = new StringBuilder();
    if (g.has("prefix")) {
      sb.append(g.get("prefix").asText());
    }
    final String rep = g.get("repeat").asText();
    for (int i = 0; i < times; i++) {
      sb.append(rep);
    }
    if (g.has("suffix")) {
      sb.append(g.get("suffix").asText());
    }
    return sb.toString();
  }

  private static String inputText(JsonNode c) {
    return c.has("generate")
        ? expand(c.get("generate"), c.get("generate").get("times").asInt())
        : c.get("input").asText();
  }

  private static String expectedText(JsonNode c) {
    final JsonNode e = c.get("expected");
    if (e.isObject() && e.has("same_as_input")) {
      return inputText(c);
    }
    if (e.isObject() && e.has("generate")) {
      return expand(e.get("generate"), e.get("generate").get("times").asInt());
    }
    return e.asText();
  }

  /** The case's {@code secrets} (absent means none). */
  private static List<String> secretsOf(JsonNode c) {
    final List<String> out = new ArrayList<>();
    if (c.has("secrets")) {
      c.get("secrets").forEach(n -> out.add(n.asText()));
    }
    return out;
  }

  /** Redactor as the error path builds it: the first secret plays the API key, the rest are extras. */
  private static Redactor redactorFor(List<String> secrets) {
    return new Redactor(secrets.get(0)).withSecrets(secrets.subList(1, secrets.size()));
  }

  private static String redactTextWith(String text, List<String> secrets) {
    return secrets.isEmpty() ? Redactor.redactText(text, NO_SECRETS) : redactorFor(secrets).redactText(text);
  }

  private static JsonNode redactJsonWith(JsonNode json, List<String> secrets) {
    return secrets.isEmpty() ? Redactor.redactJson(json, NO_SECRETS) : redactorFor(secrets).redactJson(json);
  }

  @BeforeEach
  void opsOn() {
    OpsHook.enable();
  }

  @AfterEach
  void opsOff() {
    OpsHook.disable();
  }

  @Test
  void corpusIsLoaded() {
    assertThat(cases().size()).isGreaterThanOrEqualTo(200);
  }

  @Test
  void corpusVersionRuleAndBytesAreThePinnedOnes() throws Exception {
    assertThat(CORPUS.get("version").asInt()).isEqualTo(1);
    assertThat(CORPUS.get("rule").asText()).isEqualTo("token-v1");
    final Path file = Paths.get("src/test/resources/contracts/redaction-cases.json");
    final byte[] digest =
        MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file));
    final StringBuilder hex = new StringBuilder();
    for (final byte b : digest) {
      hex.append(String.format("%02x", b));
    }
    assertThat(hex.toString()).isEqualTo(CORPUS_SHA256);
  }

  @TestFactory
  Stream<DynamicTest> corpusCasesThroughRedactor() {
    return cases().stream()
        .map(
            c ->
                dynamicTest(
                    c.get("kind").asText() + " " + c.get("id").asText(),
                    () ->
                        guarded(
                            () -> {
                      if (c.get("kind").asText().equals("text")) {
                        final String out = redactTextWith(inputText(c), secretsOf(c));
                        final String want = expectedText(c);
                        if (c.has("generate")) {
                          assertThat(out.equals(want)).isTrue();
                        } else {
                          assertThat(out).isEqualTo(want);
                        }
                      } else {
                        final JsonNode out =
                            redactJsonWith(c.get("input").deepCopy(), secretsOf(c));
                        assertThat(out).isEqualTo(c.get("expected"));
                      }
                            })));
  }

  private static long ops(String s) {
    Redactor.OPS.reset();
    Redactor.redactText(s, NO_SECRETS);
    return Redactor.OPS.sum();
  }

  @TestFactory
  Stream<DynamicTest> opsStayAtZeroByDefaultForTheOneMegabyteCases() {
    final List<JsonNode> big =
        cases().stream()
            .filter(c -> c.has("generate") && inputText(c).length() >= 1_000_000)
            .collect(Collectors.toList());
    assertThat(big.size()).isGreaterThanOrEqualTo(3);
    return big.stream()
        .map(
            c ->
                dynamicTest(
                    "ops off by default " + c.get("id").asText(),
                    () -> {
                      OpsHook.disable();
                      Redactor.OPS.reset();
                      redactTextWith(inputText(c), secretsOf(c));
                      redactTextWith(inputText(c), Arrays.asList("ea_test_key_123", "secret-value-1"));
                      assertThat(Redactor.OPS.sum()).isZero();
                    }));
  }

  @TestFactory
  Stream<DynamicTest> opsWithTheHookOnStayWithinABoundForTheOneMegabyteCasesWithSecrets() {
    final List<String> secrets = Arrays.asList("ea_test_key_123", "secret-value-1", "k/e+y=1&z");
    final List<JsonNode> big =
        cases().stream()
            .filter(c -> c.has("generate") && inputText(c).length() >= 1_000_000)
            .collect(Collectors.toList());
    assertThat(big.size()).isGreaterThanOrEqualTo(3);
    return big.stream()
        .map(
            c ->
                dynamicTest(
                    "ops bound with secrets " + c.get("id").asText(),
                    () -> {
                      OpsHook.enable();
                      final String text = inputText(c);
                      Redactor.OPS.reset();
                      redactTextWith(text, secrets);
                      assertThat(Redactor.OPS.sum()).isGreaterThan(0);
                      assertThat(Redactor.OPS.sum()).isLessThanOrEqualTo(64L * text.length());
                    }));
  }

  @TestFactory
  Stream<DynamicTest> generatedCasesAreLinear() {
    final List<JsonNode> generated =
        cases().stream().filter(c -> c.has("generate")).collect(Collectors.toList());
    assertThat(generated.size()).isGreaterThanOrEqualTo(10);
    return generated.stream()
        .map(
            c ->
                dynamicTest(
                    "linear " + c.get("id").asText(),
                    () ->
                        guarded(
                            () -> {
                      final JsonNode g = c.get("generate");
                      final int times = g.get("times").asInt();
                      final String full = expand(g, times);
                      final String half = expand(g, times / 2);
                      final long nFull = ops(full);
                      final long nHalf = ops(half);
                      assertThat(nHalf).isGreaterThan(0);
                      assertThat(nFull).isLessThanOrEqualTo(64L * full.length());
                      assertThat((double) nFull / nHalf).isLessThanOrEqualTo(2.2);
                            })));
  }

  // --- end to end through error mapping ---

  /**
   * End-to-end secrets: the first one is the client's API key when it is a valid key (visible
   * ASCII), otherwise it travels as a callback header like the rest.
   */
  private static ApiException fail(Reply reply, List<String> secrets) {
    String apiKey = "ea_test_key_123";
    final Map<String, String> headers = new LinkedHashMap<>();
    for (int i = 0; i < secrets.size(); i++) {
      final String s = secrets.get(i);
      if (i == 0 && s.matches("[\\x21-\\x7E]+")) {
        apiKey = s;
      } else {
        headers.put("X-S" + i, s);
      }
    }
    return fail(reply, headers, apiKey);
  }

  private static ApiException fail(Reply reply, Map<String, String> headers) {
    return fail(reply, headers, "ea_test_key_123");
  }

  private static ApiException fail(Reply reply, Map<String, String> headers, String apiKey) {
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
      if (headers != null) {
        cb.headers(headers);
      }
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

  /** ErrorMapper truncates redacted text to Redactor.MAX_INSPECTED_CHARS after redaction. */
  private static String truncated(String s) {
    return s.length() > Redactor.MAX_INSPECTED_CHARS
        ? s.substring(0, Redactor.MAX_INSPECTED_CHARS)
        : s;
  }

  private static void assertTextSurfaces(ApiException e, String want) {
    final String shown = truncated(want);
    if (shown.isEmpty()) {
      assertThat(e.getMessage()).isEqualTo("HTTP 400");
      assertThat(e.messages()).isEmpty();
    } else {
      assertThat(e.getMessage()).isEqualTo("HTTP 400: " + shown);
      assertThat(e.toString()).endsWith("HTTP 400: " + shown);
      assertThat(e.messages()).containsExactly(shown);
    }
  }

  private static void assertDerived(ApiException e, String textOrNull) {
    if (textOrNull == null || textOrNull.isEmpty()) {
      assertThat(e.getMessage()).isEqualTo("HTTP 400");
      assertThat(e.messages()).isEmpty();
    } else {
      final String shown = truncated(textOrNull);
      assertThat(e.getMessage()).isEqualTo("HTTP 400: " + shown);
      assertThat(e.messages()).containsExactly(shown);
    }
  }

  /**
   * Step 8: text a JSON body yields, or null. The first non-empty KnownErrors errors[].message,
   * else a non-empty top-level string message (gateway shape). Empty strings yield no text; other
   * shapes yield none.
   */
  private static String derivedText(JsonNode body) {
    if (!body.isObject()) {
      return null;
    }
    final JsonNode errors = body.get("errors");
    if (errors != null && errors.isArray()) {
      for (final JsonNode err : errors) {
        if (err.isObject() && err.path("message").isTextual()
            && !err.get("message").asText().isEmpty()) {
          return err.get("message").asText();
        }
      }
    }
    if (body.path("message").isTextual() && !body.get("message").asText().isEmpty()) {
      return body.get("message").asText();
    }
    return null;
  }

  private static boolean parsesAsJson(String s) {
    try {
      return MAPPER.readTree(s) != null && !s.trim().isEmpty();
    } catch (Exception ex) {
      return false;
    }
  }

  private static JsonNode parse(String s) {
    try {
      return MAPPER.readTree(s);
    } catch (Exception ex) {
      throw new AssertionError(ex);
    }
  }

  private static String write(JsonNode n) {
    try {
      return MAPPER.writeValueAsString(n);
    } catch (Exception ex) {
      throw new AssertionError(ex);
    }
  }

  /**
   * Every corpus case end to end: text cases as a plain-text body (skipped only when the text
   * itself parses as JSON, which the mapper would then treat as a JSON body) and inside a
   * KnownErrors message and key; json cases as the JSON body. Large generated cases are included;
   * for those, message surfaces are compared after the 64 KiB truncation that follows redaction,
   * while the JSON rawBody is compared structurally and in full (decoded JSON bodies are never
   * truncated, step 8), plus a serialised prefix check. JSON cases derive the message per step 8.
   */
  @TestFactory
  Stream<DynamicTest> everyCorpusCaseEndToEnd() {
    final List<DynamicTest> tests = new ArrayList<>();
    for (final JsonNode c : cases()) {
      final String id = c.get("id").asText();
      if (c.get("kind").asText().equals("text")) {
        final boolean large = c.has("generate");
        final String input = inputText(c);
        final String want = expectedText(c);
        if (!parsesAsJson(input)) {
          tests.add(
              dynamicTest(
                  "plain-text body " + id,
                  () ->
                      guarded(
                          () -> {
                    final ApiException e = fail(Reply.text(400, input), secretsOf(c));
                    assertTextSurfaces(e, want);
                    assertThat(e.rawBody().equals(truncated(want))).isTrue();
                    assertThat(e.codes()).isEmpty();
                    assertThat(e.requestId()).isNull();
                          })));
        }
        tests.add(
            dynamicTest(
                "KnownErrors message and key " + id,
                () ->
                    guarded(
                        () -> {
                  final ObjectNode body = MAPPER.createObjectNode();
                  final ObjectNode err = body.putArray("errors").addObject();
                  err.put("code", "BAD");
                  err.put("message", input);
                  body.put("uuid", "req-1");
                  body.put(input, "v");
                  final ApiException e = fail(Reply.json(400, write(body)), secretsOf(c));
                  assertTextSurfaces(e, want);
                  assertThat(e.codes()).containsExactly("BAD");
                  assertThat(e.requestId()).isEqualTo("req-1");
                  // JSON bodies are never truncated (step 8), large or not.
                  final ObjectNode wantBody = MAPPER.createObjectNode();
                  final ObjectNode wantErr = wantBody.putArray("errors").addObject();
                  wantErr.put("code", "BAD");
                  wantErr.put("message", want);
                  wantBody.put("uuid", "req-1");
                  wantBody.put(want, "v");
                  assertThat(parse(e.rawBody())).isEqualTo(wantBody);
                  if (large) {
                    final String sent = write(wantBody);
                    final int n = Math.min(1024, Math.min(sent.length(), e.rawBody().length()));
                    if (want.length() > Redactor.MAX_INSPECTED_CHARS) {
                      assertThat(e.rawBody().length()).isGreaterThan(Redactor.MAX_INSPECTED_CHARS);
                    }
                    assertThat(e.rawBody().substring(0, n)).isEqualTo(sent.substring(0, n));
                  }
                        })));
      } else {
        tests.add(
            dynamicTest(
                "decoded JSON body " + id,
                () ->
                    guarded(
                        () -> {
                          final ApiException e =
                              fail(Reply.json(400, write(c.get("input"))), secretsOf(c));
                          assertThat(parse(e.rawBody())).isEqualTo(c.get("expected"));
                          assertDerived(e, derivedText(c.get("expected")));
                          assertThat(e.toString()).endsWith(e.getMessage());
                          assertThat(e.codes()).isEmpty();
                          assertThat(e.requestId()).isNull();
                        })));
      }
    }
    return tests.stream();
  }

  /** 409 KnownErrors whose earlier-list id, name and creation_date all carry the case input. */
  @TestFactory
  Stream<DynamicTest> earlierListFieldsAreRedactedForEveryTextCase() {
    final List<JsonNode> texts =
        cases().stream()
            .filter(c -> c.get("kind").asText().equals("text") && !c.has("generate"))
            .collect(Collectors.toList());
    assertThat(texts.size()).isGreaterThanOrEqualTo(20);
    return texts.stream()
        .map(
            c ->
                dynamicTest(
                    "409 earlier list fields " + c.get("id").asText(),
                    () ->
                        guarded(
                            () -> {
                              final String input = inputText(c);
                              final String want = truncated(expectedText(c));
                              final ObjectNode body = MAPPER.createObjectNode();
                              final ObjectNode err = body.putArray("errors").addObject();
                              err.put("id", input);
                              err.put("name", input);
                              err.put("creation_date", input);
                              final ApiException e = fail(Reply.json(409, write(body)), secretsOf(c));
                              assertThat(e).isInstanceOf(DuplicateListUploadException.class);
                              final DuplicateListUploadException dup =
                                  (DuplicateListUploadException) e;
                              assertThat(dup.earlierListId()).isEqualTo(want);
                              assertThat(dup.earlierListName()).isEqualTo(want);
                              assertThat(dup.earlierListCreationDate()).isEqualTo(want);
                            })));
  }

  @Test
  void emailsAreRedactedBeforeSecretsSoAHeaderValueSpanningTheAtSignDoesNotSplitTheToken() {
    final Map<String, String> headers = new LinkedHashMap<>();
    headers.put("X-Auth", "smith@corp");
    final ApiException e = fail(Reply.text(400, "john.smith@corp.com"), headers);
    assertThat(e.getMessage()).isEqualTo("HTTP 400: [EMAIL]");
    assertThat(e.messages()).containsExactly("[EMAIL]");
    assertThat(e.rawBody()).isEqualTo("[EMAIL]");
  }

  @Test
  void secretsAreReplacedLongestFirst() {
    final Map<String, String> headers = new LinkedHashMap<>();
    headers.put("X-Short", "abcd");
    headers.put("X-Long", "abcdefgh");
    final ApiException e = fail(Reply.text(400, "abcdefgh"), headers);
    assertThat(e.getMessage()).isEqualTo("HTTP 400: [REDACTED]");
    assertThat(e.messages()).containsExactly("[REDACTED]");
    assertThat(e.rawBody()).isEqualTo("[REDACTED]");
  }

  @Test
  void callbackHeaderWithAddressShapeAndEchoedUserinfoNeverLeak() {
    final Map<String, String> headers = new LinkedHashMap<>();
    headers.put("X-Auth", "s3cret:abc@def");
    final String echo = "rejected X-Auth: s3cret:abc@def and user:pass@host";
    final List<Reply> replies =
        Arrays.asList(
            Reply.text(400, echo),
            Reply.json(
                400,
                "{\"size\":1,\"uuid\":\"req-1\",\"errors\":[{\"code\":\"c\",\"message\":\""
                    + echo
                    + "\",\"trace\":\"t\"}]}"));
    for (final Reply reply : replies) {
      final ApiException e = fail(reply, headers);
      final List<String> surfaces = new ArrayList<>();
      surfaces.add(String.valueOf(e.getMessage()));
      surfaces.add(e.toString());
      surfaces.add(String.valueOf(e.messages()));
      surfaces.add(String.valueOf(e.codes()));
      surfaces.add(String.valueOf(e.rawBody()));
      surfaces.add(String.valueOf(e.requestId()));
      for (final String surface : surfaces) {
        assertThat(surface).doesNotContain("s3cret")
            .doesNotContain("abc")
            .doesNotContain("pass")
            .doesNotContain("user:");
      }
      assertThat(e.getMessage()).contains("[EMAIL]");
    }
  }
}
