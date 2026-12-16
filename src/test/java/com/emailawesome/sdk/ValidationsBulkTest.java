package com.emailawesome.sdk;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.emailawesome.sdk.StubServer.Reply;
import com.emailawesome.sdk.errors.ApiException;
import com.emailawesome.sdk.errors.BadRequestException;
import com.emailawesome.sdk.errors.ConnectionException;
import com.emailawesome.sdk.errors.RateLimitedException;
import com.emailawesome.sdk.errors.ServerException;
import com.emailawesome.sdk.model.BulkValidationResult;
import com.emailawesome.sdk.model.Callback;
import com.emailawesome.sdk.model.CreateBulkValidationRequest;
import com.emailawesome.sdk.model.EmailAddressStatus;
import com.emailawesome.sdk.model.Validation;
import com.emailawesome.sdk.model.ValidationStatus;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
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
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Interface that the implementation must provide (all public):
 *
 * <pre>
 * Validations#createBulk(CreateBulkValidationRequest) : BulkValidationResult   // never retried
 * com.emailawesome.sdk.model.CreateBulkValidationRequest.builder().emails(List&lt;String&gt;)
 *     .callback(Callback).contactListId(String).build()
 * com.emailawesome.sdk.model.BulkValidationResult: getAcceptedValidations() : List&lt;Validation&gt;,
 *     getRejectedValidations() : List&lt;Map&lt;String,Object&gt;&gt; (raw objects), raw() : Map&lt;String,Object&gt;
 * 0 or more than 200 emails -> BadRequestException (as single create), before any request
 * </pre>
 */
class ValidationsBulkTest {

  private static final String VALIDATION =
      "{\"id\":\"v-1\",\"status\":\"PENDING\",\"email_address\":\"a@example.com\","
          + "\"email_address_status\":\"PENDING\",\"creation_date\":\"2026-11-01T10:00:00Z\","
          + "\"last_modification_date\":\"2026-11-01T10:00:01Z\"}";
  private static final String REJECTED =
      "{\"validation\":{\"email_address\":\"b@example.com\"},\"error\":\"nope\"}";
  private static final String WIRE =
      "{\"accepted_validations\":[" + VALIDATION + "],\"rejected_validations\":[" + REJECTED + "]}";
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

  private static List<String> emails(int n) {
    final List<String> out = new ArrayList<>();
    for (int i = 0; i < n; i++) {
      out.add("user" + i + "@example.com");
    }
    return out;
  }

  private static CreateBulkValidationRequest req(List<String> emails) {
    return CreateBulkValidationRequest.builder().emails(emails).callback(cb()).build();
  }

  @Test
  void postsEmailsResultsCallbackAndContactListIdWithHeadersUnchanged() throws Exception {
    server.enqueue(Reply.json(201, WIRE));
    final Map<String, String> headers = new LinkedHashMap<>();
    headers.put("Authorization", "Bearer abc");
    headers.put("X-Custom-Case", "KeepMe");

    client
        .validations()
        .createBulk(
            CreateBulkValidationRequest.builder()
                .emails(Arrays.asList("a@example.com", "b@example.com"))
                .callback(
                    Callback.builder()
                        .url("https://hooks.example.com/cb")
                        .method("PUT")
                        .headers(headers)
                        .build())
                .contactListId("list-1")
                .build());

    assertThat(server.requests()).hasSize(1);
    final StubServer.Captured c = server.requests().get(0);
    assertThat(c.method).isEqualTo("POST");
    assertThat(c.path).isEqualTo("/api/validations/email_validation_bulk");
    final JsonNode body = JSON.readTree(c.body);
    assertThat(body.get("emails")).hasSize(2);
    assertThat(body.get("emails").get(0).asText()).isEqualTo("a@example.com");
    assertThat(body.get("emails").get(1).asText()).isEqualTo("b@example.com");
    assertThat(body.get("contact_list_id").asText()).isEqualTo("list-1");
    final JsonNode rc = body.get("results_callback");
    assertThat(rc.get("url").asText()).isEqualTo("https://hooks.example.com/cb");
    assertThat(rc.get("method").asText()).isEqualTo("PUT");
    assertThat(rc.get("headers")).hasSize(2);
    assertThat(rc.get("headers").get("Authorization").asText()).isEqualTo("Bearer abc");
    assertThat(rc.get("headers").get("X-Custom-Case").asText()).isEqualTo("KeepMe");
    assertThat(body).hasSize(3);
  }

  @Test
  void omitsContactListIdWhenAbsentAndDefaultsMethodToPost() throws Exception {
    server.enqueue(Reply.json(201, WIRE));
    client.validations().createBulk(req(Collections.singletonList("a@example.com")));
    final JsonNode body = JSON.readTree(server.requests().get(0).body);
    assertThat(body.has("contact_list_id")).isFalse();
    assertThat(body.get("results_callback").get("method").asText()).isEqualTo("POST");
  }

  @Test
  void exposesAcceptedValidationsRejectedRawObjectsAndRaw() throws Exception {
    server.enqueue(Reply.json(201, WIRE));
    final BulkValidationResult out =
        client.validations().createBulk(req(Collections.singletonList("a@example.com")));

    assertThat(out.getAcceptedValidations()).hasSize(1);
    final Validation v = out.getAcceptedValidations().get(0);
    assertThat(v.getId()).isEqualTo("v-1");
    assertThat(v.getStatus()).isEqualTo(ValidationStatus.PENDING);
    assertThat(v.getEmailAddress()).isEqualTo("a@example.com");
    assertThat(v.getEmailAddressStatus()).isEqualTo(EmailAddressStatus.PENDING);
    assertThat(out.getRejectedValidations()).hasSize(1);
    assertThat(out.getRejectedValidations().get(0)).containsEntry("error", "nope");
    assertThat(out.getRejectedValidations().get(0)).containsKey("validation");
    assertThat(out.raw()).containsKeys("accepted_validations", "rejected_validations");
    assertThat(out.raw()).hasSize(2);
    assertThatThrownBy(() -> out.raw().put("x", "y"))
        .isInstanceOf(UnsupportedOperationException.class);
    assertThatThrownBy(() -> out.getAcceptedValidations().clear())
        .isInstanceOf(UnsupportedOperationException.class);
  }

  @Test
  void toleratesUnknownFieldsAndOpenEnumValues() {
    server.enqueue(
        Reply.json(
            201,
            "{\"accepted_validations\":["
                + VALIDATION
                    .replace("\"PENDING\",\"email_address\"", "\"BRAND_NEW\",\"email_address\"")
                    .replace("}", ",\"shiny\":42}")
                + "],\"rejected_validations\":[],\"extra_top_level\":true}"));
    final BulkValidationResult out =
        client.validations().createBulk(req(Collections.singletonList("a@example.com")));
    final Validation v = out.getAcceptedValidations().get(0);
    assertThat(v.getStatus().raw()).isEqualTo("BRAND_NEW");
    assertThat(v.getStatus()).isEqualTo(ValidationStatus.of("BRAND_NEW"));
    assertThat(v.raw()).containsEntry("shiny", 42);
    assertThat(out.getRejectedValidations()).isEmpty();
    assertThat(out.raw()).containsEntry("extra_top_level", true);
  }

  @ParameterizedTest
  @ValueSource(ints = {0, 201})
  void rejectsOutOfRangeEmailCountLocallyWithBadRequestAndNoRequest(int n) {
    assertThatThrownBy(() -> client.validations().createBulk(req(emails(n))))
        .isExactlyInstanceOf(BadRequestException.class);
    assertThat(server.requestCount()).isZero();
  }

  @Test
  void twoHundredEmailsIsASingleRequestWithoutChunking() throws Exception {
    server.enqueue(Reply.json(201, WIRE));
    client.validations().createBulk(req(emails(200)));
    assertThat(server.requestCount()).isEqualTo(1);
    assertThat(JSON.readTree(server.requests().get(0).body).get("emails")).hasSize(200);
  }

  @Test
  void a400KnownErrorsBodyMapsToBadRequestWithCodesMessagesAndRequestId() {
    server.enqueue(
        Reply.json(
            400,
            "{\"size\":2,\"uuid\":\"req-77\",\"errors\":["
                + "{\"code\":\"bulk_limit\",\"message\":\"Too many\",\"trace\":\"t1\"},"
                + "{\"code\":\"invalid_email\",\"message\":\"Bad email\",\"trace\":\"t2\"}]}"));
    assertThatThrownBy(
            () -> client.validations().createBulk(req(Collections.singletonList("a@example.com"))))
        .isInstanceOfSatisfying(
            BadRequestException.class,
            e -> {
              assertThat(e.codes()).containsExactly("bulk_limit", "invalid_email");
              assertThat(e.messages()).containsExactly("Too many", "Bad email");
              assertThat(e.requestId()).isEqualTo("req-77");
            });
    assertThat(server.requestCount()).isEqualTo(1);
  }

  @Test
  void a429IsNeverRetried() {
    server.enqueue(Reply.json(429, "{\"message\":\"slow down\"}"), Reply.json(201, WIRE));
    assertThatThrownBy(
            () -> client.validations().createBulk(req(Collections.singletonList("a@example.com"))))
        .isInstanceOf(RateLimitedException.class);
    assertThat(server.requestCount()).isEqualTo(1);
    assertThat(delays).isEmpty();
  }

  @ParameterizedTest
  @ValueSource(ints = {502, 503, 504})
  void a5xxIsNeverRetriedAndOutcomeIsUnknown(int status) {
    server.enqueue(Reply.json(status, "{\"message\":\"x\"}"), Reply.json(201, WIRE));
    assertThatThrownBy(
            () -> client.validations().createBulk(req(Collections.singletonList("a@example.com"))))
        .isInstanceOfSatisfying(
            ServerException.class, e -> assertThat(e.outcomeUnknown()).isTrue());
    assertThat(server.requestCount()).isEqualTo(1);
    assertThat(delays).isEmpty();
  }

  @Test
  void aNetworkErrorIsNeverRetriedAndOutcomeIsUnknown() {
    server.enqueue(Reply.dropConnection(), Reply.json(201, WIRE));
    assertThatThrownBy(
            () -> client.validations().createBulk(req(Collections.singletonList("a@example.com"))))
        .isInstanceOfSatisfying(
            ConnectionException.class, e -> assertThat(e.outcomeUnknown()).isTrue());
    assertThat(server.requestCount()).isEqualTo(1);
  }

  @Test
  void callbackHeaderValueEchoedInAnErrorBodyIsRedacted() {
    server.enqueue(
        Reply.json(
            400,
            "{\"size\":1,\"uuid\":\"u\",\"errors\":[{\"code\":\"c\","
                + "\"message\":\"rejected header tok_abc123 here\",\"trace\":\"t\"}]}"));
    final Map<String, String> headers = new LinkedHashMap<>();
    headers.put("X-Custom", "tok_abc123");
    final CreateBulkValidationRequest request =
        CreateBulkValidationRequest.builder()
            .emails(Collections.singletonList("a@example.com"))
            .callback(
                Callback.builder().url("https://hooks.example.com/cb").headers(headers).build())
            .build();
    assertThatThrownBy(() -> client.validations().createBulk(request))
        .isInstanceOfSatisfying(
            ApiException.class,
            e -> {
              assertThat(e.messages()).containsExactly("rejected header [REDACTED] here");
              assertThat(String.valueOf(e.getMessage()))
                  .contains("[REDACTED]")
                  .doesNotContain("tok_abc123");
              assertThat(String.valueOf(e.rawBody())).doesNotContain("tok_abc123");
            });
  }
}
