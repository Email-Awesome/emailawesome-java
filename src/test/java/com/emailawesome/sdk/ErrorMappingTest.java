package com.emailawesome.sdk;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.emailawesome.sdk.StubServer.Reply;
import com.emailawesome.sdk.errors.ApiException;
import com.emailawesome.sdk.errors.AuthenticationException;
import com.emailawesome.sdk.errors.BadRequestException;
import com.emailawesome.sdk.errors.DuplicateListUploadException;
import com.emailawesome.sdk.errors.EmailAwesomeException;
import com.emailawesome.sdk.errors.NotFoundException;
import com.emailawesome.sdk.errors.RateLimitedException;
import com.emailawesome.sdk.errors.ServerException;
import java.time.Duration;
import java.util.Arrays;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Error mapping. Uses unsafe requests (safe=false) so that 429/5xx map straight to an exception
 * without retries; retry behaviour is covered by RetryPolicyTest.
 */
class ErrorMappingTest {

  private static final String KNOWN =
      "{\"size\":2,\"uuid\":\"req-uuid-1\",\"errors\":["
          + "{\"code\":\"invalid_email\",\"message\":\"Email is not valid\",\"trace\":\"t1\"},"
          + "{\"code\":\"other\",\"message\":\"Second\",\"trace\":\"t2\"}]}";

  private static EmailAwesomeClient client(StubServer stub) {
    return EmailAwesomeClient.builder()
        .env(name -> null)
        .apiKey("k")
        .baseUrl(stub.baseUrl())
        .sleeper(millis -> {})
        .jitter(() -> 0.0)
        .build();
  }

  private static EmailAwesomeException failWith(Reply reply) {
    try (StubServer stub = new StubServer();
        EmailAwesomeClient client = client(stub)) {
      stub.enqueue(reply);
      try {
        client.send("POST", "/api/validations/email_validation", "{}", false);
      } catch (EmailAwesomeException e) {
        return e;
      }
      throw new AssertionError("expected an EmailAwesomeException");
    }
  }

  @Test
  void knownErrorsBodyIsParsedIntoCodesMessagesAndRequestId() {
    final EmailAwesomeException e = failWith(Reply.json(400, KNOWN));
    assertThat(e).isInstanceOf(BadRequestException.class);
    final ApiException api = (ApiException) e;
    assertThat(api.httpStatus()).isEqualTo(400);
    assertThat(api.codes()).containsExactly("invalid_email", "other");
    assertThat(api.messages()).containsExactly("Email is not valid", "Second");
    assertThat(api.requestId()).isEqualTo("req-uuid-1");
    assertThat(api.rawBody()).isEqualTo(KNOWN);
    assertThat(api.getMessage()).contains("Email is not valid");
  }

  @Test
  void gatewayMessageBodyIsParsed() {
    final EmailAwesomeException e = failWith(Reply.json(403, "{\"message\":\"Forbidden\"}"));
    assertThat(e).isInstanceOf(AuthenticationException.class);
    final ApiException api = (ApiException) e;
    assertThat(api.messages()).containsExactly("Forbidden");
    assertThat(api.codes()).isEmpty();
    assertThat(api.requestId()).isNull();
    assertThat(api.getMessage()).contains("Forbidden");
  }

  @Test
  void plainTextBodyIsKeptRaw() {
    final EmailAwesomeException e = failWith(Reply.text(404, "no such thing"));
    assertThat(e).isInstanceOf(NotFoundException.class);
    final ApiException api = (ApiException) e;
    assertThat(api.rawBody()).isEqualTo("no such thing");
    assertThat(api.getMessage()).contains("no such thing");
    assertThat(api.codes()).isEmpty();
  }

  @ParameterizedTest
  @CsvSource({
    "400,com.emailawesome.sdk.errors.BadRequestException",
    "401,com.emailawesome.sdk.errors.AuthenticationException",
    "403,com.emailawesome.sdk.errors.AuthenticationException",
    "404,com.emailawesome.sdk.errors.NotFoundException",
    "409,com.emailawesome.sdk.errors.DuplicateListUploadException",
    "429,com.emailawesome.sdk.errors.RateLimitedException",
    "500,com.emailawesome.sdk.errors.ServerException",
    "502,com.emailawesome.sdk.errors.ServerException",
    "503,com.emailawesome.sdk.errors.ServerException",
    "504,com.emailawesome.sdk.errors.ServerException"
  })
  void classIsChosenByStatusAlone(int status, String expectedClass) throws Exception {
    final Class<?> expected = Class.forName(expectedClass);
    // The body parse must never change the class: try every body flavour.
    for (final Reply reply :
        Arrays.asList(
            Reply.json(status, KNOWN),
            Reply.json(status, "{\"message\":\"x\"}"),
            Reply.text(status, "plain"),
            Reply.json(status, "{not json"),
            Reply.json(status, "[1,2]"),
            Reply.json(status, "{\"errors\":\"oops\"}"),
            new Reply(status, ""))) {
      final EmailAwesomeException e = failWith(reply);
      assertThat(e).isInstanceOf(expected).isInstanceOf(ApiException.class);
      assertThat(((ApiException) e).httpStatus()).isEqualTo(status);
    }
  }

  @Test
  void hierarchyAllExtendsEmailAwesomeException() {
    assertThat(EmailAwesomeException.class).isAssignableFrom(ApiException.class);
    for (final Class<?> c :
        Arrays.asList(
            BadRequestException.class,
            AuthenticationException.class,
            NotFoundException.class,
            DuplicateListUploadException.class,
            RateLimitedException.class,
            ServerException.class)) {
      assertThat(ApiException.class).isAssignableFrom(c);
    }
    assertThat(RuntimeException.class).isAssignableFrom(EmailAwesomeException.class);
  }

  @Test
  void duplicateListUploadCarriesTheEarlierListFields() {
    // Body shape per openapi DuplicateListUploadError, carried as the KnownErrors item.
    final String body =
        "{\"size\":1,\"uuid\":\"u-9\",\"errors\":[{\"code\":\"duplicate_list_upload\","
            + "\"message\":\"Duplicate upload\",\"trace\":\"t\",\"id\":\"list-1\","
            + "\"name\":\"Q3 leads.csv\",\"creation_date\":\"2026-11-01T10:15:30Z\"}]}";
    final EmailAwesomeException e = failWith(Reply.json(409, body));
    assertThat(e).isInstanceOf(DuplicateListUploadException.class);
    final DuplicateListUploadException dup = (DuplicateListUploadException) e;
    assertThat(dup.httpStatus()).isEqualTo(409);
    assertThat(dup.earlierListId()).isEqualTo("list-1");
    assertThat(dup.earlierListName()).isEqualTo("Q3 leads.csv");
    assertThat(dup.earlierListCreationDate()).isEqualTo("2026-11-01T10:15:30Z");
    assertThat(dup.requestId()).isEqualTo("u-9");
  }

  @Test
  void duplicateListUploadWithoutEarlierListFieldsStillMapsWithNulls() {
    final String body =
        "{\"size\":1,\"uuid\":\"u\",\"errors\":[{\"code\":\"duplicate_list_upload\",\"message\":\"Dup\"}]}";
    final EmailAwesomeException e = failWith(Reply.json(409, body));
    assertThat(e).isInstanceOf(DuplicateListUploadException.class);
    assertThat(((DuplicateListUploadException) e).earlierListId()).isNull();
  }

  @Test
  void any409IsADuplicateListUploadExceptionWithoutEarlierListFields() {
    for (final Reply reply :
        Arrays.asList(
            Reply.json(
                409,
                "{\"size\":1,\"uuid\":\"u\",\"errors\":[{\"code\":\"conflict\",\"message\":\"x\"}]}"),
            Reply.text(409, "conflict"),
            Reply.json(409, "{not json"),
            new Reply(409, ""))) {
      final EmailAwesomeException e = failWith(reply);
      assertThat(e).isInstanceOf(DuplicateListUploadException.class);
      final DuplicateListUploadException dup = (DuplicateListUploadException) e;
      assertThat(dup.httpStatus()).isEqualTo(409);
      assertThat(dup.earlierListId()).isNull();
      assertThat(dup.earlierListName()).isNull();
      assertThat(dup.earlierListCreationDate()).isNull();
    }
  }

  @Test
  void earlierListFieldsAreNonNullOnlyWhenFirstErrorCarriesIdNameAndCreationDate() {
    final String full =
        "{\"size\":1,\"uuid\":\"u\",\"errors\":[{\"code\":\"conflict\",\"message\":\"x\","
            + "\"id\":\"l-1\",\"name\":\"n.csv\",\"creation_date\":\"2026-11-01T10:15:30Z\"}]}";
    final DuplicateListUploadException withFields =
        (DuplicateListUploadException) failWith(Reply.json(409, full));
    assertThat(withFields.earlierListId()).isEqualTo("l-1");
    assertThat(withFields.earlierListName()).isEqualTo("n.csv");
    assertThat(withFields.earlierListCreationDate()).isEqualTo("2026-11-01T10:15:30Z");

    // Fields on a later error item do not count: only errors[0] is consulted.
    final String second =
        "{\"size\":2,\"uuid\":\"u\",\"errors\":[{\"code\":\"conflict\",\"message\":\"x\"},"
            + "{\"code\":\"y\",\"message\":\"z\",\"id\":\"l-2\",\"name\":\"m\","
            + "\"creation_date\":\"2026-11-02T00:00:00Z\"}]}";
    final DuplicateListUploadException later =
        (DuplicateListUploadException) failWith(Reply.json(409, second));
    assertThat(later.earlierListId()).isNull();
    assertThat(later.earlierListName()).isNull();
    assertThat(later.earlierListCreationDate()).isNull();
  }

  private static final String KEY = "test-key-abc";
  private static final String EMAIL = "jane.doe@example.com";

  private static EmailAwesomeClient echoClient(StubServer stub) {
    return EmailAwesomeClient.builder()
        .env(name -> null)
        .apiKey(KEY)
        .baseUrl(stub.baseUrl())
        .sleeper(millis -> {})
        .jitter(() -> 0.0)
        .build();
  }

  private static EmailAwesomeException failEchoing(Reply reply) {
    try (StubServer stub = new StubServer();
        EmailAwesomeClient client = echoClient(stub)) {
      stub.enqueue(reply);
      try {
        client.send(
            "POST", "/api/validations/email_validation", "{\"email\":\"" + EMAIL + "\"}", false);
      } catch (EmailAwesomeException e) {
        return e;
      }
      throw new AssertionError("expected an EmailAwesomeException");
    }
  }

  private static void assertNoSecretsInChain(Throwable t) {
    Throwable cur = t;
    int depth = 0;
    while (cur != null && depth++ < 20) {
      assertThat(String.valueOf(cur.getMessage())).doesNotContain(KEY).doesNotContain(EMAIL);
      assertThat(cur.toString()).doesNotContain(KEY).doesNotContain(EMAIL);
      cur = cur.getCause();
    }
  }

  @Test
  void knownErrorsMessagesEchoingKeyAndEmailAreRedactedButTheRestIsKept() {
    final String body =
        "{\"size\":1,\"uuid\":\"u\",\"errors\":[{\"code\":\"invalid_email\","
            + "\"message\":\"Rejected " + EMAIL + " for key " + KEY + " today\",\"trace\":\"t\"}]}";
    final EmailAwesomeException e = failEchoing(Reply.json(400, body));
    assertThat(e).isInstanceOf(BadRequestException.class);
    assertNoSecretsInChain(e);
    assertThat(e.getMessage())
        .contains("Rejected [EMAIL] for key [REDACTED] today")
        .contains("400");
  }

  @Test
  void plainTextBodyEchoingKeyAndEmailIsRedactedButTheRestIsKept() {
    final EmailAwesomeException e =
        failEchoing(Reply.text(500, "boom for " + EMAIL + " using " + KEY + " failed"));
    assertThat(e).isInstanceOf(ServerException.class);
    assertNoSecretsInChain(e);
    assertThat(e.getMessage()).contains("boom for [EMAIL] using [REDACTED] failed");
  }

  @Test
  void gatewayMessageEchoingKeyAndEmailIsRedacted() {
    final EmailAwesomeException e =
        failEchoing(Reply.json(403, "{\"message\":\"Forbidden " + KEY + " " + EMAIL + "\"}"));
    assertThat(e).isInstanceOf(AuthenticationException.class);
    assertNoSecretsInChain(e);
    assertThat(e.getMessage()).contains("Forbidden [REDACTED] [EMAIL]");
  }

  @Test
  void duplicateUploadEchoingKeyAndEmailIsRedacted() {
    final EmailAwesomeException e =
        failEchoing(Reply.text(409, "already uploaded by " + EMAIL + " with " + KEY));
    assertThat(e).isInstanceOf(DuplicateListUploadException.class);
    assertNoSecretsInChain(e);
    assertThat(e.getMessage()).contains("already uploaded by [EMAIL] with [REDACTED]");
  }

  @Test
  void rateLimitedExposesRetryAfterSeconds() {
    final EmailAwesomeException e =
        failWith(Reply.json(429, "{\"message\":\"Too Many Requests\"}").header("Retry-After", "7"));
    assertThat(e).isInstanceOf(RateLimitedException.class);
    assertThat(((RateLimitedException) e).retryAfter()).contains(Duration.ofSeconds(7));
  }

  @Test
  void rateLimitedWithoutHeaderHasNoRetryAfter() {
    final EmailAwesomeException e = failWith(Reply.json(429, "{\"message\":\"Too Many Requests\"}"));
    assertThat(((RateLimitedException) e).retryAfter()).isEmpty();
  }

  @Test
  void rateLimitedWithUnparseableRetryAfterHasNoRetryAfter() {
    final EmailAwesomeException e =
        failWith(Reply.json(429, "{}").header("Retry-After", "soon-ish"));
    assertThat(e).isInstanceOf(RateLimitedException.class);
    assertThat(((RateLimitedException) e).retryAfter()).isEmpty();
  }

  @Test
  void rawBodyIsAlwaysAvailableEvenForEmptyBody() {
    final EmailAwesomeException e = failWith(new Reply(500, ""));
    assertThat(e).isInstanceOf(ServerException.class);
    assertThatThrownBy(() -> { throw e; }).hasMessageContaining("500");
    assertThat(((ApiException) e).rawBody()).isEmpty();
  }

  private static final String[] EMAILS = {
    "josé@acme.com", "a@bücher.de", "用户@例子.广告", "o'neil@acme.com"
  };

  private static void assertRedacted(EmailAwesomeException e, String email) {
    final ApiException api = (ApiException) e;
    assertThat(e.getMessage()).doesNotContain(email);
    assertThat(e.toString()).doesNotContain(email);
    assertThat(api.rawBody()).doesNotContain(email);
    assertThat(String.join("|", api.messages())).doesNotContain(email);
  }

  @Test
  void internationalisedEmailsAreRedactedInKnownErrorsMessages() {
    for (final String email : EMAILS) {
      final EmailAwesomeException e =
          failWith(
              Reply.json(
                  400,
                  "{\"size\":1,\"uuid\":\"u\",\"errors\":[{\"code\":\"c\",\"message\":\"bad "
                      + email
                      + " here\",\"trace\":\"t\"}]}"));
      assertRedacted(e, email);
      assertThat(((ApiException) e).messages().get(0)).contains("[EMAIL]");
      assertThat(e.getMessage()).contains("[EMAIL]");
      assertThat(((ApiException) e).rawBody()).contains("[EMAIL]");
    }
  }

  @Test
  void internationalisedEmailsAreRedactedInGatewayMessages() {
    for (final String email : EMAILS) {
      final EmailAwesomeException e =
          failWith(Reply.json(403, "{\"message\":\"nope " + email + " x\"}"));
      assertRedacted(e, email);
      assertThat(((ApiException) e).messages().get(0)).contains("[EMAIL]");
      assertThat(e.getMessage()).contains("[EMAIL]");
      assertThat(((ApiException) e).rawBody()).contains("[EMAIL]");
    }
  }

  @Test
  void internationalisedEmailsAreRedactedInPlainTextBodies() {
    for (final String email : EMAILS) {
      final EmailAwesomeException e = failWith(Reply.text(502, "upstream failed for " + email));
      assertRedacted(e, email);
      assertThat(((ApiException) e).rawBody()).contains("[EMAIL]");
    }
  }

  @Test
  void jsonEscapedEmailsAreRedactedAfterDecoding() {
    final EmailAwesomeException e =
        failWith(
            Reply.json(
                400,
                "{\"size\":2,\"uuid\":\"u\",\"errors\":["
                    + "{\"code\":\"c\",\"message\":\"bad jos\\u00e9@acme.com\",\"trace\":\"t\"},"
                    + "{\"code\":\"d\",\"message\":\"bad john\\u0040acme.com\",\"trace\":\"t\"}]}"));
    final ApiException api = (ApiException) e;
    assertThat(api.messages()).hasSize(2);
    for (final String m : api.messages()) {
      assertThat(m).contains("[EMAIL]").doesNotContain("acme.com");
    }
    assertThat(e.getMessage()).doesNotContain("acme.com").contains("[EMAIL]");
    assertThat(e.toString()).doesNotContain("acme.com");
  }

  // ---- fix-cycle-2: addresses followed by punctuation ----

  private static final String LONG_LOCAL = "q".repeat(70);

  /** Text, expected redacted text (null = only the forbidden/kept checks), forbidden fragments. */
  static Stream<Arguments> punctuatedEmails() {
    return Stream.of(
        Arguments.of(
            "Email jane.doe@example.com. is invalid",
            "Email [EMAIL]. is invalid",
            new String[] {"jane.doe", "example", "example.com."}),
        Arguments.of(
            "boom for jane.doe@example.com.",
            "boom for [EMAIL].",
            new String[] {"jane.doe", "example"}),
        Arguments.of(
            "(josé@acme.com),", "([EMAIL]),", new String[] {"josé", "acme", "com)"}),
        Arguments.of(
            "user@bücher.de...", "[EMAIL]...", new String[] {"user@", "bücher", "cher.de"}),
        Arguments.of("<a@b.co>", "<[EMAIL]>", new String[] {"a@", "b.co"}),
        Arguments.of("\"x@y.org\";", "[EMAIL];", new String[] {"x@", "y.org"}),
        Arguments.of("see a@b.co!", "see [EMAIL]!", new String[] {"a@", "b.co"}),
        Arguments.of("a@b.co?x=1", "[EMAIL]", new String[] {"a@", "b.co"}),
        Arguments.of(
            "bad " + LONG_LOCAL + "@example.com.",
            "bad [EMAIL].",
            new String[] {"qqqq", "example"}),
        Arguments.of(
            "उपयोगकर्ता@उदाहरण.भारत.",
            "[EMAIL].",
            new String[] {"उपयोगकर्ता", "उदाहरण", "भारत"}),
        Arguments.of(
            "jose\u0301@acme.com.", "[EMAIL].", new String[] {"jose", "acme", "\u0301"}),
        Arguments.of(
            "a@bu\u0308cher.de.", "[EMAIL].", new String[] {"a@", "@bu", "cher.de", "\u0308"}),
        Arguments.of(
            "ผู้ใช้@ตัวอย่าง.ไทย.", "[EMAIL].", new String[] {"ผู้ใช้", "ตัวอย่าง", "ไทย"}),
        Arguments.of(
            "\"jane.doe\"@example.com.", "[EMAIL].", new String[] {"jane.doe", "example"}),
        Arguments.of("user@[192.168.0.1].", "[EMAIL]].", new String[] {"user@", "192.168"}),
        Arguments.of(
            "GET /v1/check?email=a%40b.com&x=1 failed",
            "GET [EMAIL] failed",
            new String[] {"b.com", "a%40"}));
  }

  private static String jsonEscape(String s) {
    return s.replace("\\", "\\\\").replace("\"", "\\\"");
  }

  private static void assertNoFragments(String actual, String[] forbidden) {
    for (final String f : forbidden) {
      assertThat(actual).doesNotContain(f);
    }
  }

  private static void assertPunctuatedRedaction(
      EmailAwesomeException e, String text, String expected, String[] forbidden, boolean rawIsText) {
    final ApiException api = (ApiException) e;
    assertNoFragments(e.getMessage(), forbidden);
    assertNoFragments(e.toString(), forbidden);
    assertNoFragments(String.join("|", api.messages()), forbidden);
    assertNoFragments(api.rawBody(), forbidden);
    assertThat(api.rawBody()).contains("[EMAIL]");
    if (expected != null) {
      assertThat(e.getMessage()).contains(expected);
      assertThat(String.join("|", api.messages())).contains(expected);
      if (rawIsText) {
        assertThat(api.rawBody()).isEqualTo(expected);
      } else {
        assertThat(api.rawBody()).contains(jsonEscape(expected));
      }
    } else {
      assertThat(e.getMessage()).contains("&x=1");
      assertThat(api.rawBody()).contains("&x=1");
    }
  }

  @ParameterizedTest
  @MethodSource("punctuatedEmails")
  void emailsFollowedByPunctuationAreRedactedInKnownErrorsMessages(
      String text, String expected, String[] forbidden) {
    final EmailAwesomeException e =
        failWith(
            Reply.json(
                400,
                "{\"size\":1,\"uuid\":\"u\",\"errors\":[{\"code\":\"c\",\"message\":\""
                    + jsonEscape(text)
                    + "\",\"trace\":\"t\"}]}"));
    assertPunctuatedRedaction(e, text, expected, forbidden, false);
  }

  @ParameterizedTest
  @MethodSource("punctuatedEmails")
  void emailsFollowedByPunctuationAreRedactedInGatewayMessages(
      String text, String expected, String[] forbidden) {
    final EmailAwesomeException e =
        failWith(Reply.json(403, "{\"message\":\"" + jsonEscape(text) + "\"}"));
    assertPunctuatedRedaction(e, text, expected, forbidden, false);
  }

  @ParameterizedTest
  @MethodSource("punctuatedEmails")
  void emailsFollowedByPunctuationAreRedactedInPlainTextBodies(
      String text, String expected, String[] forbidden) {
    final EmailAwesomeException e = failWith(Reply.text(502, text));
    assertPunctuatedRedaction(e, text, expected, forbidden, true);
  }

  @Test
  void duplicateUploadEarlierListNameContainingAnEmailIsRedacted() {
    final String body =
        "{\"size\":1,\"uuid\":\"u\",\"errors\":[{\"code\":\"duplicate_list_upload\","
            + "\"message\":\"Duplicate upload\",\"trace\":\"t\",\"id\":\"list-1\","
            + "\"name\":\"leads jane.doe@example.com final.csv\","
            + "\"creation_date\":\"2026-11-01T10:15:30Z\"}]}";
    final EmailAwesomeException e = failWith(Reply.json(409, body));
    assertThat(e).isInstanceOf(DuplicateListUploadException.class);
    final DuplicateListUploadException dup = (DuplicateListUploadException) e;
    assertThat(dup.earlierListName())
        .contains("leads")
        .contains("final.csv")
        .doesNotContain("jane.doe")
        .doesNotContain("example.com");
    assertThat(dup.rawBody()).doesNotContain("jane.doe").doesNotContain("example.com");
    assertThat(dup.earlierListId()).isEqualTo("list-1");
  }

  // --- Jackson's number-length guard must stay on (no number DoS) ---

  @Test
  void hugeNumberBodyIsNotParsedAsJsonAndMapsFastAsCappedPlainText() {
    final int digits = 5_000_000;
    final StringBuilder sb = new StringBuilder(digits + 16);
    sb.append("{\"a\":");
    for (int i = 0; i < digits; i++) {
      sb.append((char) ('1' + (i % 9)));
    }
    sb.append('}');
    final String body = sb.toString();
    final ErrorMapper mapper = new ErrorMapper(new Redactor("k"));

    final ApiException e =
        org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(
            java.time.Duration.ofSeconds(2), () -> mapper.map(400, body, null));

    // The number exceeds the default limit, so the body is not JSON: plain text, redacted, capped
    // at 65,536 code units after redaction.
    final String shown = body.substring(0, 65_536);
    assertThat(e).isInstanceOf(BadRequestException.class);
    assertThat(e.getMessage()).isEqualTo("HTTP 400: " + shown);
    assertThat(e.messages()).containsExactly(shown);
    assertThat(e.rawBody()).isEqualTo(shown);
    assertThat(e.codes()).isEmpty();
    assertThat(e.requestId()).isNull();
  }
}
