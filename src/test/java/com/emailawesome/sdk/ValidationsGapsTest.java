package com.emailawesome.sdk;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.emailawesome.sdk.StubServer.Reply;
import com.emailawesome.sdk.errors.ApiException;
import com.emailawesome.sdk.errors.EmailAwesomeException;
import com.emailawesome.sdk.errors.ServerException;
import com.emailawesome.sdk.errors.TimeoutException;
import com.emailawesome.sdk.model.BulkValidationResult;
import com.emailawesome.sdk.model.Callback;
import com.emailawesome.sdk.model.CreateBulkValidationRequest;
import com.emailawesome.sdk.model.CreateValidationRequest;
import com.emailawesome.sdk.model.EmailAddressStatus;
import com.emailawesome.sdk.model.Validation;
import com.emailawesome.sdk.model.ValidationStatus;
import java.time.Duration;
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

/** Behaviour test gaps for create and createBulk. */
class ValidationsGapsTest {

  private static final String VALIDATION =
      "{\"id\":\"v-1\",\"status\":\"PENDING\",\"email_address\":\"a@example.com\","
          + "\"email_address_status\":\"VALID\",\"creation_date\":\"2026-11-01T10:00:00Z\","
          + "\"last_modification_date\":\"2026-11-01T10:00:01Z\"}";
  private static final String REJECTED =
      "{\"validation\":{\"email_address\":\"b@example.com\",\"n\":[1,{\"k\":null}]},\"error\":\"nope\"}";
  private static final String WIRE =
      "{\"accepted_validations\":[" + VALIDATION + "],\"rejected_validations\":[" + REJECTED + "]}";

  private StubServer server;
  private EmailAwesomeClient client;
  private final List<Long> sleeps = Collections.synchronizedList(new ArrayList<>());

  private EmailAwesomeClient build(Duration timeout) {
    return EmailAwesomeClient.builder()
        .apiKey("ea_test_key_123")
        .baseUrl(server.baseUrl())
        .timeout(timeout)
        .sleeper(sleeps::add)
        .jitter(() -> 0)
        .build();
  }

  @BeforeEach
  void setUp() {
    server = new StubServer();
    client = build(Duration.ofSeconds(5));
  }

  @AfterEach
  void tearDown() {
    client.close();
    server.close();
  }

  private static Callback cb() {
    return Callback.builder().url("https://hooks.example.com/cb").build();
  }

  private static CreateBulkValidationRequest bulk(Callback callback) {
    return CreateBulkValidationRequest.builder()
        .emails(Collections.singletonList("a@example.com"))
        .callback(callback)
        .build();
  }

  // --- timeout and 500 on create / createBulk: outcome unknown, exactly one call ---

  @Test
  void createTimeoutIsATimeoutExceptionWithOutcomeUnknownAndOneCall() {
    try (EmailAwesomeClient c = build(Duration.ofMillis(200))) {
      server.fallback(Reply.json(201, "{}").delay(1500));
      assertThatThrownBy(
              () ->
                  c.validations()
                      .create(
                          CreateValidationRequest.builder()
                              .email("jane@example.com")
                              .callback(cb())
                              .build()))
          .isInstanceOfSatisfying(
              TimeoutException.class, e -> assertThat(e.outcomeUnknown()).isTrue());
      assertThat(server.requestCount()).isEqualTo(1);
      assertThat(sleeps).isEmpty();
    }
  }

  @Test
  void createBulkTimeoutIsATimeoutExceptionWithOutcomeUnknownAndOneCall() {
    try (EmailAwesomeClient c = build(Duration.ofMillis(200))) {
      server.fallback(Reply.json(201, "{}").delay(1500));
      assertThatThrownBy(() -> c.validations().createBulk(bulk(cb())))
          .isInstanceOfSatisfying(
              TimeoutException.class, e -> assertThat(e.outcomeUnknown()).isTrue());
      assertThat(server.requestCount()).isEqualTo(1);
      assertThat(sleeps).isEmpty();
    }
  }

  @Test
  void create500IsAServerExceptionWithOutcomeUnknownAndOneCall() {
    server.enqueue(Reply.json(500, "{\"message\":\"boom\"}"), Reply.json(201, VALIDATION));
    assertThatThrownBy(
            () ->
                client
                    .validations()
                    .create(
                        CreateValidationRequest.builder()
                            .email("jane@example.com")
                            .callback(cb())
                            .build()))
        .isInstanceOfSatisfying(
            ServerException.class, e -> assertThat(e.outcomeUnknown()).isTrue());
    assertThat(server.requestCount()).isEqualTo(1);
    assertThat(sleeps).isEmpty();
  }

  @Test
  void createBulk500IsAServerExceptionWithOutcomeUnknownAndOneCall() {
    server.enqueue(Reply.json(500, "{\"message\":\"boom\"}"), Reply.json(201, WIRE));
    assertThatThrownBy(() -> client.validations().createBulk(bulk(cb())))
        .isInstanceOfSatisfying(
            ServerException.class, e -> assertThat(e.outcomeUnknown()).isTrue());
    assertThat(server.requestCount()).isEqualTo(1);
    assertThat(sleeps).isEmpty();
  }

  // --- callback header values never leave createBulk errors ---

  @ParameterizedTest(name = "{0}")
  @CsvSource(
      delimiter = '|',
      value = {
        "400 KnownErrors|400|{\"size\":1,\"uuid\":\"u\",\"errors\":[{\"code\":\"c\",\"message\":\"rejected Authorization: Bearer s3cr3t-value X-Custom: tok_abc123\",\"trace\":\"t\"}]}",
        "500 gateway|500|{\"message\":\"rejected Authorization: Bearer s3cr3t-value X-Custom: tok_abc123\"}",
        "400 plain text|400|rejected Authorization: Bearer s3cr3t-value X-Custom: tok_abc123",
        "500 plain text|500|rejected Authorization: Bearer s3cr3t-value X-Custom: tok_abc123"
      })
  void createBulkErrorsNeverShowCallbackHeaderValues(String name, int status, String body) {
    server.enqueue(body.startsWith("{") ? Reply.json(status, body) : Reply.text(status, body));
    final Map<String, String> headers = new LinkedHashMap<>();
    headers.put("Authorization", "Bearer s3cr3t-value");
    headers.put("X-Custom", "tok_abc123");
    final Callback callback =
        Callback.builder().url("https://hooks.example.com/cb").headers(headers).build();
    Throwable thrown = null;
    try {
      client.validations().createBulk(bulk(callback));
    } catch (RuntimeException e) {
      thrown = e;
    }
    assertThat(thrown).isInstanceOf(ApiException.class);
    final ApiException api = (ApiException) thrown;
    final List<String> surfaces = new ArrayList<>();
    surfaces.add(String.valueOf(api.getMessage()));
    surfaces.add(api.toString());
    surfaces.add(String.valueOf(api.messages()));
    surfaces.add(String.valueOf(api.codes()));
    surfaces.add(String.valueOf(api.rawBody()));
    surfaces.add(callback.toString());
    for (final String s : surfaces) {
      assertThat(s).doesNotContain("s3cr3t-value").doesNotContain("tok_abc123");
    }
    assertThat(api.rawBody()).contains("[REDACTED]");
  }

  // --- the accepted Validation, field by field ---

  @Test
  void bulkAcceptedValidationIsPinnedFieldByFieldIncludingBothDates() {
    server.enqueue(Reply.json(201, WIRE));
    final BulkValidationResult out = client.validations().createBulk(bulk(cb()));
    final Validation v = out.getAcceptedValidations().get(0);
    assertThat(v.getId()).isEqualTo("v-1");
    assertThat(v.getStatus()).isEqualTo(ValidationStatus.PENDING);
    assertThat(v.getEmailAddress()).isEqualTo("a@example.com");
    assertThat(v.getEmailAddressStatus()).isEqualTo(EmailAddressStatus.VALID);
    assertThat(v.getCreationDate()).isEqualTo("2026-11-01T10:00:00Z");
    assertThat(v.getLastModificationDate()).isEqualTo("2026-11-01T10:00:01Z");
    assertThat(v.raw()).hasSize(6);
  }

  @Test
  void createAcceptedValidationIsPinnedFieldByFieldIncludingBothDates() {
    server.enqueue(Reply.json(201, VALIDATION));
    final Validation v =
        client
            .validations()
            .create(
                CreateValidationRequest.builder()
                    .email("a@example.com")
                    .callback(cb())
                    .build());
    assertThat(v.getId()).isEqualTo("v-1");
    assertThat(v.getStatus()).isEqualTo(ValidationStatus.PENDING);
    assertThat(v.getEmailAddress()).isEqualTo("a@example.com");
    assertThat(v.getEmailAddressStatus()).isEqualTo(EmailAddressStatus.VALID);
    assertThat(v.getCreationDate()).isEqualTo("2026-11-01T10:00:00Z");
    assertThat(v.getLastModificationDate()).isEqualTo("2026-11-01T10:00:01Z");
  }

  // --- deep equality ---

  @Test
  void rejectedEntriesAndRawAreDeeplyEqualToTheWireStructure() {
    server.enqueue(Reply.json(201, WIRE));
    final BulkValidationResult out = client.validations().createBulk(bulk(cb()));

    final Map<String, Object> inner = new LinkedHashMap<>();
    inner.put("email_address", "b@example.com");
    inner.put("n", Arrays.<Object>asList(1, Collections.singletonMap("k", null)));
    final Map<String, Object> expected = new LinkedHashMap<>();
    expected.put("validation", inner);
    expected.put("error", "nope");
    assertThat(out.getRejectedValidations()).hasSize(1);
    assertThat(out.getRejectedValidations().get(0)).isEqualTo(expected);
    assertThat(out.raw().get("rejected_validations"))
        .isEqualTo(Collections.singletonList(expected));
    assertThat(out.raw().get("accepted_validations"))
        .isEqualTo(Collections.singletonList(out.getAcceptedValidations().get(0).raw()));
    assertThat(out.raw().keySet()).containsExactly("accepted_validations", "rejected_validations");
  }

  // --- invalid method on bulk ---

  @ParameterizedTest
  @ValueSource(strings = {"TRACE", "CONNECT", "", "PATCHX"})
  void bulkInvalidCallbackMethodIsRejectedLocallyBeforeAnyRequest(String method) {
    assertThatThrownBy(
            () ->
                client
                    .validations()
                    .createBulk(
                        bulk(
                            Callback.builder()
                                .url("https://hooks.example.com/cb")
                                .method(method)
                                .build())))
        .isInstanceOf(EmailAwesomeException.class);
    assertThat(server.requestCount()).isZero();
  }

  // --- falsy and wrong-typed values ---

  @ParameterizedTest
  @ValueSource(strings = {"false", "0", "\"\"", "0.0", "true", "1"})
  void falsyOrWrongTypedListsAreMalformedForBulk(String value) {
    for (final String field : new String[] {"accepted_validations", "rejected_validations"}) {
      server.enqueue(Reply.json(201, "{\"" + field + "\":" + value + "}"));
      assertThatThrownBy(() -> client.validations().createBulk(bulk(cb())))
          .isExactlyInstanceOf(ApiException.class);
    }
  }

  @Test
  void nullAndAbsentListsAreEmptyForBulk() {
    server.enqueue(
        Reply.json(201, "{\"accepted_validations\":null,\"rejected_validations\":null}"),
        Reply.json(201, "{}"));
    for (int i = 0; i < 2; i++) {
      final BulkValidationResult out = client.validations().createBulk(bulk(cb()));
      assertThat(out.getAcceptedValidations()).isEmpty();
      assertThat(out.getRejectedValidations()).isEmpty();
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {"false", "0", "\"\"", "0.0", "true", "5", "\"x\"", "[]", "null"})
  void aScalarOrNonObjectCreateBodyIsMalformed(String body) {
    server.enqueue(Reply.json(201, body));
    assertThatThrownBy(
            () ->
                client
                    .validations()
                    .create(
                        CreateValidationRequest.builder()
                            .email("a@example.com")
                            .callback(cb())
                            .build()))
        .isExactlyInstanceOf(ApiException.class)
        .hasNoCause();
  }
}
