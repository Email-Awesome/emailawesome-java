package com.emailawesome.sdk;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.emailawesome.sdk.StubServer.Reply;
import com.emailawesome.sdk.errors.ApiException;
import com.emailawesome.sdk.errors.ConnectionException;
import com.emailawesome.sdk.errors.EmailAwesomeException;
import com.emailawesome.sdk.errors.ServerException;
import com.emailawesome.sdk.model.Callback;
import com.emailawesome.sdk.model.CreateValidationRequest;
import com.emailawesome.sdk.model.EmailAddressStatus;
import com.emailawesome.sdk.model.Validation;
import com.emailawesome.sdk.model.ValidationStatus;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Interface that the implementation must provide (all public):
 *
 * <pre>
 * EmailAwesomeClient#validations() : Validations
 *   Validation create(CreateValidationRequest)   // unsafe: never retried
 *   Validation get(String id)                    // safe: retried, id URL-encoded
 * com.emailawesome.sdk.model.CreateValidationRequest.builder().email(String).callback(Callback)
 *     .forceCacheRefresh(boolean).build()        // default false
 * com.emailawesome.sdk.model.Callback.builder().url(String).method(String).headers(Map)
 *     .build()                                   // method default "POST"; invalid method -> EmailAwesomeException
 *                                                //   at build() or create(), before any request
 * com.emailawesome.sdk.model.Validation: getId(), getStatus() : ValidationStatus, getEmailAddress(),
 *     getEmailAddressStatus() : EmailAddressStatus, getCreationDate(), getLastModificationDate(),
 *     raw() : unmodifiable Map&lt;String,Object&gt; of the decoded wire object (unknown fields kept)
 * ValidationStatus / EmailAddressStatus: open enum value classes with public static constants,
 *     static of(String), raw(), equals/hashCode/toString; ValidationStatus#isFinal()
 * ServerException#outcomeUnknown() (new): true when raised by an unsafe request
 * </pre>
 */
class ValidationsCreateTest {

  private static final String WIRE =
      "{\"id\":\"v-123\",\"status\":\"PENDING\",\"email_address\":\"jane@example.com\","
          + "\"email_address_status\":\"PENDING\",\"creation_date\":\"2026-11-01T10:00:00Z\","
          + "\"last_modification_date\":\"2026-11-01T10:00:01Z\"}";
  private static final ObjectMapper JSON = new ObjectMapper();

  private StubServer server;
  private EmailAwesomeClient client;
  private final List<Long> delays = Collections.synchronizedList(new ArrayList<>());

  @BeforeEach
  void setUp() {
    server = new StubServer();
    client =
        EmailAwesomeClient.builder()
            .apiKey("ea_test_key_123")
            .baseUrl(server.baseUrl())
            .sleeper(delays::add)
            .jitter(() -> 0)
            .build();
  }

  @AfterEach
  void tearDown() {
    client.close();
    server.close();
  }

  private static Callback cb() {
    return Callback.builder().url("https://hooks.example.com/cb").build();
  }

  private static CreateValidationRequest req(Callback callback) {
    return CreateValidationRequest.builder().email("jane@example.com").callback(callback).build();
  }

  @Test
  void createPostsSnakeCaseBodyWithHeadersPassedThrough() throws Exception {
    server.enqueue(Reply.json(201, WIRE));
    final Map<String, String> headers = new LinkedHashMap<>();
    headers.put("Authorization", "Bearer abc");
    headers.put("X-Custom-Case", "KeepMe");

    final Validation out =
        client
            .validations()
            .create(
                CreateValidationRequest.builder()
                    .email("jane@example.com")
                    .callback(
                        Callback.builder()
                            .url("https://hooks.example.com/cb")
                            .method("PUT")
                            .headers(headers)
                            .build())
                    .forceCacheRefresh(true)
                    .build());

    assertThat(server.requests()).hasSize(1);
    final StubServer.Captured c = server.requests().get(0);
    assertThat(c.method).isEqualTo("POST");
    assertThat(c.path).isEqualTo("/api/validations/email_validation");
    final JsonNode body = JSON.readTree(c.body);
    assertThat(body.get("email").asText()).isEqualTo("jane@example.com");
    assertThat(body.get("force_cache_refresh").asBoolean()).isTrue();
    final JsonNode rc = body.get("results_callback");
    assertThat(rc.get("url").asText()).isEqualTo("https://hooks.example.com/cb");
    assertThat(rc.get("method").asText()).isEqualTo("PUT");
    assertThat(rc.get("headers").get("Authorization").asText()).isEqualTo("Bearer abc");
    assertThat(rc.get("headers").get("X-Custom-Case").asText()).isEqualTo("KeepMe");
    assertThat(rc.get("headers")).hasSize(2);
    assertThat(out.getId()).isEqualTo("v-123");
  }

  @Test
  void createDefaultsCallbackMethodToPostAndForceCacheRefreshToFalse() throws Exception {
    server.enqueue(Reply.json(201, WIRE));
    client.validations().create(req(cb()));
    final JsonNode body = JSON.readTree(server.requests().get(0).body);
    assertThat(body.get("results_callback").get("method").asText()).isEqualTo("POST");
    assertThat(body.get("force_cache_refresh").asBoolean()).isFalse();
  }

  @Test
  void returnsATypedImmutableValidation() {
    server.enqueue(Reply.json(201, WIRE));
    final Validation out = client.validations().create(req(cb()));
    assertThat(out.getId()).isEqualTo("v-123");
    assertThat(out.getStatus()).isEqualTo(ValidationStatus.PENDING);
    assertThat(out.getEmailAddress()).isEqualTo("jane@example.com");
    assertThat(out.getEmailAddressStatus()).isEqualTo(EmailAddressStatus.PENDING);
    assertThat(out.getCreationDate()).isEqualTo("2026-11-01T10:00:00Z");
    assertThat(out.getLastModificationDate()).isEqualTo("2026-11-01T10:00:01Z");
    assertThat(out.raw()).containsEntry("id", "v-123").containsEntry("status", "PENDING");
    assertThatThrownBy(() -> out.raw().put("x", "y"))
        .isInstanceOf(UnsupportedOperationException.class);
  }

  @Test
  void preservesUnknownFieldsAndUnknownStatusValues() {
    server.enqueue(
        Reply.json(
            201,
            WIRE.replace("\"PENDING\",\"email_address\"", "\"BRAND_NEW_STATE\",\"email_address\"")
                .replace("}", ",\"shiny_new_field\":42}")));
    final Validation out = client.validations().create(req(cb()));
    assertThat(out.getStatus().raw()).isEqualTo("BRAND_NEW_STATE");
    assertThat(out.getStatus()).isNotEqualTo(ValidationStatus.PENDING);
    assertThat(out.getStatus()).isEqualTo(ValidationStatus.of("BRAND_NEW_STATE"));
    assertThat(out.raw()).containsEntry("shiny_new_field", 42);
  }

  @Test
  void rejectedInsufficientCreditsIsAStatusNotAnError() {
    server.enqueue(
        Reply.json(
            201,
            WIRE.replace("\"PENDING\",\"email_address\"", "\"REJECTED_INSUFFICIENT_CREDITS\",\"email_address\"")));
    final Validation out = client.validations().create(req(cb()));
    assertThat(out.getStatus()).isEqualTo(ValidationStatus.REJECTED_INSUFFICIENT_CREDITS);
    assertThat(out.getStatus().raw()).isEqualTo("REJECTED_INSUFFICIENT_CREDITS");
    assertThat(out.getStatus().isFinal()).isTrue();
  }

  @Test
  void invalidCallbackMethodIsRejectedLocallyBeforeAnyRequest() {
    assertThatThrownBy(
            () ->
                client
                    .validations()
                    .create(
                        req(
                            Callback.builder()
                                .url("https://hooks.example.com/cb")
                                .method("TRACE")
                                .build())))
        .isInstanceOf(EmailAwesomeException.class);
    assertThat(server.requestCount()).isZero();
  }

  @Test
  void createIsNeverRetriedOn503AndOutcomeIsUnknown() {
    server.enqueue(Reply.json(503, "{\"message\":\"unavailable\"}"), Reply.json(201, WIRE));
    assertThatThrownBy(() -> client.validations().create(req(cb())))
        .isInstanceOfSatisfying(
            ServerException.class, e -> assertThat(e.outcomeUnknown()).isTrue());
    assertThat(server.requestCount()).isEqualTo(1);
    assertThat(delays).isEmpty();
  }

  @Test
  void createIsNeverRetriedOnIoErrorAndOutcomeIsUnknown() {
    server.enqueue(Reply.dropConnection(), Reply.json(201, WIRE));
    assertThatThrownBy(() -> client.validations().create(req(cb())))
        .isInstanceOfSatisfying(
            ConnectionException.class, e -> assertThat(e.outcomeUnknown()).isTrue());
    assertThat(server.requestCount()).isEqualTo(1);
  }

  @Test
  void getUrlEncodesTheIdAndReturnsAValidation() {
    server.enqueue(Reply.json(200, WIRE));
    final Validation out = client.validations().get("a/b c?d");
    final StubServer.Captured c = server.requests().get(0);
    assertThat(c.method).isEqualTo("GET");
    assertThat(c.path).isEqualTo("/api/validations/email_validation/a%2Fb%20c%3Fd");
    assertThat(out.getEmailAddressStatus()).isEqualTo(EmailAddressStatus.PENDING);
  }

  @Test
  void getIsRetriedAsSafe() {
    server.enqueue(Reply.json(503, "{\"message\":\"x\"}"), Reply.json(200, WIRE));
    final Validation out = client.validations().get("v-123");
    assertThat(server.requestCount()).isEqualTo(2);
    assertThat(out.getId()).isEqualTo("v-123");
  }

  @Test
  void a500OnGetIsAServerExceptionWithOutcomeKnown() {
    client.close();
    client =
        EmailAwesomeClient.builder()
            .apiKey("ea_test_key_123")
            .baseUrl(server.baseUrl())
            .maxRetries(0)
            .build();
    server.enqueue(Reply.json(500, "{\"message\":\"boom\"}"));
    assertThatThrownBy(() -> client.validations().get("v-123"))
        .isInstanceOfSatisfying(
            ServerException.class, e -> assertThat(e.outcomeUnknown()).isFalse());
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "COMPLETE",
        "FAILED",
        "FAILED_EXPIRED",
        "IN_PROGRESS_EXPIRED",
        "PENDING_EXPIRED",
        "REJECTED_INSUFFICIENT_CREDITS",
        "BILLING_EXPIRED"
      })
  void isFinalIsTrueFor(String s) {
    assertThat(ValidationStatus.of(s).isFinal()).isTrue();
  }

  @ParameterizedTest
  @ValueSource(strings = {"PENDING_BILLING", "PENDING", "IN_PROGRESS", "SOMETHING_NEW", ""})
  void isFinalIsFalseFor(String s) {
    assertThat(ValidationStatus.of(s).isFinal()).isFalse();
  }

  @Test
  void statusConstantsMatchTheirWireValues() {
    assertThat(ValidationStatus.COMPLETE.raw()).isEqualTo("COMPLETE");
    assertThat(ValidationStatus.of("COMPLETE")).isSameAs(ValidationStatus.COMPLETE).isEqualTo(ValidationStatus.COMPLETE);
    assertThat(EmailAddressStatus.VALID.raw()).isEqualTo("VALID");
  }

  // --- Constitution V.5: callback header values echoed by the server never appear anywhere ---

  private static final List<String> SECRETS =
      Arrays.asList("Bearer s3cr3t-value", "s3cr3t-value", "tok_abc123");
  private static final String ECHO =
      "rejected headers Authorization: Bearer s3cr3t-value X-Custom: tok_abc123";
  private PrintStream origOut;
  private PrintStream origErr;
  private ByteArrayOutputStream logged;

  @BeforeEach
  void captureStreams() {
    origOut = System.out;
    origErr = System.err;
    logged = new ByteArrayOutputStream();
    final PrintStream ps = new PrintStream(logged, true);
    System.setOut(ps);
    System.setErr(ps);
  }

  @AfterEach
  void restoreStreams() {
    System.setOut(origOut);
    System.setErr(origErr);
  }

  @ParameterizedTest(name = "{0}")
  @CsvSource(
      delimiter = '|',
      value = {
        "400 KnownErrors|400|{\"size\":1,\"uuid\":\"u\",\"errors\":[{\"code\":\"c\",\"message\":\"rejected headers Authorization: Bearer s3cr3t-value X-Custom: tok_abc123\",\"trace\":\"t\"}]}",
        "409 KnownErrors|409|{\"size\":1,\"uuid\":\"u\",\"errors\":[{\"code\":\"c\",\"message\":\"rejected headers Authorization: Bearer s3cr3t-value X-Custom: tok_abc123\",\"trace\":\"rejected headers Authorization: Bearer s3cr3t-value X-Custom: tok_abc123\"}]}",
        "500 gateway message|500|{\"message\":\"rejected headers Authorization: Bearer s3cr3t-value X-Custom: tok_abc123\"}",
        "400 plain text|400|rejected headers Authorization: Bearer s3cr3t-value X-Custom: tok_abc123",
        "500 plain text|500|rejected headers Authorization: Bearer s3cr3t-value X-Custom: tok_abc123"
      })
  void callbackHeaderSecretsNeverLeak(String name, int status, String body) {
    final boolean json = body.startsWith("{");
    server.enqueue(json ? Reply.json(status, body) : Reply.text(status, body));
    final Map<String, String> headers = new LinkedHashMap<>();
    headers.put("Authorization", "Bearer s3cr3t-value");
    headers.put("X-Custom", "tok_abc123");
    final Callback callback =
        Callback.builder().url("https://hooks.example.com/cb").headers(headers).build();

    Throwable thrown = null;
    try {
      client.validations().create(req(callback));
    } catch (RuntimeException e) {
      thrown = e;
    }
    assertThat(thrown).isInstanceOf(EmailAwesomeException.class);

    final List<String> surfaces = new ArrayList<>();
    for (Throwable t = thrown; t != null; t = t.getCause()) {
      surfaces.add(String.valueOf(t.getMessage()));
      surfaces.add(t.toString());
    }
    if (thrown instanceof com.emailawesome.sdk.errors.ApiException) {
      final com.emailawesome.sdk.errors.ApiException api =
          (com.emailawesome.sdk.errors.ApiException) thrown;
      surfaces.add(String.valueOf(api.messages()));
      surfaces.add(String.valueOf(api.codes()));
      surfaces.add(String.valueOf(api.rawBody()));
    }
    surfaces.add(logged.toString());
    surfaces.add(callback.toString());
    for (final String surface : surfaces) {
      for (final String secret : SECRETS) {
        assertThat(surface).doesNotContain(secret);
      }
    }
  }

  private static ApiException createFailing(
      StubServer s, EmailAwesomeClient c, String email, Map<String, String> headers, String body) {
    s.enqueue(Reply.json(400, body));
    final Callback callback =
        Callback.builder().url("https://hooks.example.com/cb").headers(headers).build();
    try {
      c.validations()
          .create(CreateValidationRequest.builder().email(email).callback(callback).build());
    } catch (ApiException e) {
      return e;
    }
    throw new AssertionError("expected ApiException");
  }

  @ParameterizedTest(name = "{0}")
  @CsvSource(
      delimiter = '|',
      value = {
        "john.smith@corp.com|X-User|smith",
        "john.smith@corp.com|X-User|john",
        "john.doe@corp.com|X-Tenant|john.doe",
        "john.smith@corp.com|X-Tenant|corp"
      })
  void emailsAreRedactedBeforeSecrets(String email, String headerName, String headerValue) {
    final Map<String, String> headers = new LinkedHashMap<>();
    headers.put(headerName, headerValue);
    final String body =
        "{\"size\":1,\"uuid\":\"u\",\"errors\":[{\"code\":\"c\",\"message\":\"invalid "
            + email
            + " rejected\",\"trace\":\"t\"}]}";
    final ApiException e = createFailing(server, client, email, headers, body);

    final List<String> surfaces = new ArrayList<>();
    surfaces.add(String.valueOf(e.getMessage()));
    surfaces.add(String.valueOf(e.messages()));
    surfaces.add(String.valueOf(e.rawBody()));
    for (final String surface : surfaces) {
      assertThat(surface).contains("[EMAIL]");
      for (final String leaked : Arrays.asList("john", "smith", "corp.com", "doe")) {
        assertThat(surface).doesNotContain(leaked);
      }
    }
  }

  @Test
  void shortSecretsDoNotDamageStructuredFields() {
    final Map<String, String> headers = new LinkedHashMap<>();
    headers.put("X-Api-Version", "1");
    headers.put("X-Flag", "on");
    headers.put("X-Long", "tok_secret");
    final ApiException e =
        createFailing(
            server,
            client,
            "jane@example.com",
            headers,
            "{\"uuid\":\"1f0c-aaaa\",\"errors\":[{\"code\":\"E1001\","
                + "\"message\":\"bad tok_secret on connection\"}]}");

    assertThat(e.requestId()).isEqualTo("1f0c-aaaa");
    assertThat(e.codes()).containsExactly("E1001");
    final String joined = String.join(" ", e.messages());
    assertThat(joined).contains("connection").contains("[REDACTED]").doesNotContain("tok_secret");
  }

  @Test
  void callbackHeaderWithNullNameIsRejectedAtBuild() {
    final Map<String, String> headers = new LinkedHashMap<>();
    headers.put(null, "v");
    assertThatThrownBy(
            () -> Callback.builder().url("https://hooks.example.com/cb").headers(headers).build())
        .isInstanceOf(EmailAwesomeException.class);
    assertThat(server.requestCount()).isZero();
  }

  @Test
  void callbackHeaderWithNullValueIsRejectedAtBuild() {
    final Map<String, String> headers = new LinkedHashMap<>();
    headers.put("X-Name", null);
    assertThatThrownBy(
            () -> Callback.builder().url("https://hooks.example.com/cb").headers(headers).build())
        .isInstanceOf(EmailAwesomeException.class);
    assertThat(server.requestCount()).isZero();
  }
}
