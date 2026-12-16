package com.emailawesome.sdk;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.emailawesome.sdk.StubServer.Reply;
import com.emailawesome.sdk.errors.BadRequestException;
import com.emailawesome.sdk.errors.ConnectionException;
import com.emailawesome.sdk.errors.RateLimitedException;
import com.emailawesome.sdk.errors.ServerException;
import com.emailawesome.sdk.errors.TimeoutException;
import com.emailawesome.sdk.model.MxRecord;
import com.emailawesome.sdk.model.RealtimeMode;
import com.emailawesome.sdk.model.RealtimeResult;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.http.HttpRequest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Interface that the implementation must provide:
 *
 * <pre>
 * EmailAwesomeClient#realtime() : Realtime                       // public
 *   RealtimeResult validate(String email, RealtimeMode mode)     // public; never retried
 * com.emailawesome.sdk.model.RealtimeMode                        // public enum: STANDARD, EXTENDED
 * com.emailawesome.sdk.model.RealtimeResult                      // immutable, all getters nullable
 *   getEmailAddress(), getStatus(), getClassification()          // String; unknown values kept raw
 *   getMxRecords() : List&lt;MxRecord&gt;                              // empty list when absent
 *   getValidator(), getDomain(), getRootDomain(), getInferredEmailProvider() : String
 *   getIps() : List&lt;String&gt;                                      // empty list when absent
 *   raw() : unmodifiable Map&lt;String,Object&gt; (unknown fields kept)
 * com.emailawesome.sdk.model.MxRecord: getPref() : Integer, getHostname() : String
 * Realtime.STANDARD_TIMEOUT = 15 s, Realtime.EXTENDED_TIMEOUT = 40 s   // package-private Duration constants
 * Test seams, package-private on EmailAwesomeClient.Builder:
 *   requestObserver(Consumer&lt;HttpRequest&gt;)  // called with the exact HttpRequest just before it is sent
 *   realtimeTimeouts(Duration standard, Duration extended)  // overrides the two timeouts (test shrink)
 * </pre>
 *
 * Timeout proof (no 15 s wait): the observer sees the real HttpRequest, whose timeout() is asserted;
 * a shrunken realtimeTimeouts proves the timeout is applied and raises TimeoutException.
 */
class RealtimeTest {

  private static final ObjectMapper JSON = new ObjectMapper();
  private static final String EMAIL = "jane.secret@example.com";
  private static final String DIRECT = "/api/validations/email_validation/realtime/direct";
  private static final String EXTENDED = DIRECT + "/extended";
  private static final String WIRE =
      "{\"email_address\":\"jane.secret@example.com\",\"status\":\"COMPLETE\","
          + "\"classification\":\"VALID\",\"mx_records\":[{\"pref\":10,\"hostname\":\"mx1.example.com\"},"
          + "{\"pref\":20,\"hostname\":\"mx2.example.com\"}],\"validator\":\"smtp\","
          + "\"domain\":\"example.com\",\"root_domain\":\"example.com\","
          + "\"inferred_email_provider\":\"google\",\"ips\":[\"1.2.3.4\",\"5.6.7.8\"]}";

  private StubServer server;
  private EmailAwesomeClient client;
  private final List<HttpRequest> observed = Collections.synchronizedList(new ArrayList<>());
  private final List<Long> sleeps = Collections.synchronizedList(new ArrayList<>());

  private EmailAwesomeClient.Builder builder() {
    return EmailAwesomeClient.builder()
        .apiKey("ea_test_key_123")
        .baseUrl(server.baseUrl())
        .sleeper(sleeps::add)
        .jitter(() -> 0)
        .requestObserver(observed::add);
  }

  @BeforeEach
  void setUp() {
    server = new StubServer();
    client = builder().build();
  }

  @AfterEach
  void tearDown() {
    client.close();
    server.close();
  }

  @Test
  void standardModePostsToDirectWithOnlyEmailAddress() throws Exception {
    server.enqueue(Reply.json(200, WIRE));
    client.realtime().validate(EMAIL, RealtimeMode.STANDARD);

    assertThat(server.requestCount()).isEqualTo(1);
    final StubServer.Captured c = server.requests().get(0);
    assertThat(c.method).isEqualTo("POST");
    assertThat(c.path).isEqualTo(DIRECT);
    assertThat(c.headers.get("x-api-key")).isEqualTo("ea_test_key_123");
    assertThat(c.headers.get("content-type")).isEqualTo("application/json");
    final JsonNode body = JSON.readTree(c.body);
    assertThat(body.size()).isEqualTo(1);
    assertThat(body.get("email_address").asText()).isEqualTo(EMAIL);
  }

  @Test
  void extendedModePostsToDirectExtended() throws Exception {
    server.enqueue(Reply.json(200, WIRE));
    client.realtime().validate(EMAIL, RealtimeMode.EXTENDED);

    assertThat(server.requestCount()).isEqualTo(1);
    final StubServer.Captured c = server.requests().get(0);
    assertThat(c.method).isEqualTo("POST");
    assertThat(c.path).isEqualTo(EXTENDED);
    assertThat(JSON.readTree(c.body).get("email_address").asText()).isEqualTo(EMAIL);
  }

  @Test
  void timeoutConstantsAre15And40Seconds() {
    assertThat(Realtime.STANDARD_TIMEOUT).isEqualTo(Duration.ofSeconds(15));
    assertThat(Realtime.EXTENDED_TIMEOUT).isEqualTo(Duration.ofSeconds(40));
  }

  @Test
  void standardRequestCarries15SecondTimeoutAndExtendedCarries40() {
    server.enqueue(Reply.json(200, WIRE), Reply.json(200, WIRE));
    client.realtime().validate(EMAIL, RealtimeMode.STANDARD);
    client.realtime().validate(EMAIL, RealtimeMode.EXTENDED);

    assertThat(observed).hasSize(2);
    assertThat(observed.get(0).uri().getPath()).isEqualTo(DIRECT);
    assertThat(observed.get(0).timeout()).isEqualTo(Optional.of(Duration.ofSeconds(15)));
    assertThat(observed.get(1).uri().getPath()).isEqualTo(EXTENDED);
    assertThat(observed.get(1).timeout()).isEqualTo(Optional.of(Duration.ofSeconds(40)));
  }

  @Test
  void realtimeTimeoutsAreIndependentOfTheClientDefaultTimeout() {
    try (EmailAwesomeClient shortDefault = builder().timeout(Duration.ofMillis(200)).build()) {
      server.enqueue(Reply.json(200, WIRE).delay(600), Reply.json(200, WIRE));
      final RealtimeResult out = shortDefault.realtime().validate(EMAIL, RealtimeMode.STANDARD);
      assertThat(out.getStatus()).isEqualTo("COMPLETE");
      assertThat(observed.get(0).timeout()).isEqualTo(Optional.of(Duration.ofSeconds(15)));
    }
  }

  @Test
  void otherOperationsKeepTheConfiguredDefaultTimeout() {
    server.enqueue(Reply.json(200, WIRE));
    client.realtime().validate(EMAIL, RealtimeMode.STANDARD);
    server.enqueue(Reply.json(200, "{\"id\":\"v1\",\"status\":\"PENDING\"}"));
    client.validations().get("v1");

    assertThat(observed.get(1).timeout()).isEqualTo(Optional.of(Duration.ofSeconds(30)));
  }

  @Test
  void aClientTimeoutIsATimeoutExceptionAfterExactlyOneRequest() {
    try (EmailAwesomeClient shrunk =
        builder().realtimeTimeouts(Duration.ofMillis(200), Duration.ofMillis(200)).build()) {
      server.fallback(Reply.json(200, WIRE).delay(1500));
      assertThatThrownBy(() -> shrunk.realtime().validate(EMAIL, RealtimeMode.STANDARD))
          .isInstanceOf(TimeoutException.class)
          .satisfies(e -> assertThat(e.getMessage()).doesNotContain(EMAIL));
      assertThat(server.requestCount()).isEqualTo(1);
      assertThatThrownBy(() -> shrunk.realtime().validate(EMAIL, RealtimeMode.EXTENDED))
          .isInstanceOf(TimeoutException.class);
      assertThat(server.requestCount()).isEqualTo(2);
      assertThat(sleeps).isEmpty();
    }
  }

  @ParameterizedTest
  @ValueSource(ints = {502, 503, 504})
  void serverErrorsAreNeverRetried(int status) {
    for (final RealtimeMode mode : RealtimeMode.values()) {
      server.fallback(Reply.json(status, "{\"errors\":[{\"code\":\"X\",\"message\":\"m\"}]}"));
      final int before = server.requestCount();
      assertThatThrownBy(() -> client.realtime().validate(EMAIL, mode))
          .isInstanceOf(ServerException.class);
      assertThat(server.requestCount() - before).isEqualTo(1);
    }
    assertThat(sleeps).isEmpty();
  }

  @Test
  void rateLimitedIsNeverRetried() {
    server.fallback(Reply.json(429, "{}").header("Retry-After", "1"));
    assertThatThrownBy(() -> client.realtime().validate(EMAIL, RealtimeMode.STANDARD))
        .isInstanceOf(RateLimitedException.class);
    assertThat(server.requestCount()).isEqualTo(1);
    assertThat(sleeps).isEmpty();
  }

  @Test
  void aDroppedConnectionIsNeverRetried() {
    server.fallback(Reply.dropConnection());
    assertThatThrownBy(() -> client.realtime().validate(EMAIL, RealtimeMode.EXTENDED))
        .isInstanceOf(ConnectionException.class);
    assertThat(server.requestCount()).isEqualTo(1);
    assertThat(sleeps).isEmpty();
  }

  @Test
  void resultIsTypedWithEveryField() {
    server.enqueue(Reply.json(200, WIRE));
    final RealtimeResult r = client.realtime().validate(EMAIL, RealtimeMode.STANDARD);

    assertThat(r.getEmailAddress()).isEqualTo(EMAIL);
    assertThat(r.getStatus()).isEqualTo("COMPLETE");
    assertThat(r.getClassification()).isEqualTo("VALID");
    assertThat(r.getMxRecords()).hasSize(2);
    final MxRecord first = r.getMxRecords().get(0);
    assertThat(first.getPref()).isEqualTo(10);
    assertThat(first.getHostname()).isEqualTo("mx1.example.com");
    assertThat(r.getMxRecords().get(1).getPref()).isEqualTo(20);
    assertThat(r.getMxRecords().get(1).getHostname()).isEqualTo("mx2.example.com");
    assertThat(r.getValidator()).isEqualTo("smtp");
    assertThat(r.getDomain()).isEqualTo("example.com");
    assertThat(r.getRootDomain()).isEqualTo("example.com");
    assertThat(r.getInferredEmailProvider()).isEqualTo("google");
    assertThat(r.getIps()).containsExactly("1.2.3.4", "5.6.7.8");
    assertThat(r.raw().get("validator")).isEqualTo("smtp");
    assertThatThrownBy(() -> r.raw().put("x", "y"))
        .isInstanceOf(UnsupportedOperationException.class);
  }

  @Test
  void absentFieldsAreNullOrEmptyListsAndUnknownFieldsAreKept() {
    server.enqueue(Reply.json(200, "{\"status\":\"COMPLETE\",\"future_field\":{\"a\":1}}"));
    final RealtimeResult r = client.realtime().validate(EMAIL, RealtimeMode.STANDARD);

    assertThat(r.getStatus()).isEqualTo("COMPLETE");
    assertThat(r.getEmailAddress()).isNull();
    assertThat(r.getClassification()).isNull();
    assertThat(r.getMxRecords()).isEmpty();
    assertThat(r.getIps()).isEmpty();
    assertThat(r.getValidator()).isNull();
    assertThat(r.raw()).containsKey("future_field");
  }

  @Test
  void unknownStatusAndClassificationAreKeptAsRawStrings() {
    server.enqueue(
        Reply.json(200, "{\"status\":\"BRAND_NEW_STATUS\",\"classification\":\"SOMETHING_ELSE\"}"));
    final RealtimeResult r = client.realtime().validate(EMAIL, RealtimeMode.STANDARD);

    assertThat(r.getStatus()).isEqualTo("BRAND_NEW_STATUS");
    assertThat(r.getClassification()).isEqualTo("SOMETHING_ELSE");
  }

  @Test
  void aServerTimeoutFallbackResultIsReturnedAsAResultNotAnError() {
    server.enqueue(Reply.json(200, "{\"email_address\":\"jane.secret@example.com\",\"status\":\"TIMEOUT\"}"));
    final RealtimeResult r = client.realtime().validate(EMAIL, RealtimeMode.STANDARD);
    assertThat(r.getStatus()).isEqualTo("TIMEOUT");
  }

  @Test
  void badRequestKnownErrorsMapsToBadRequestExceptionWithoutTheEmail() {
    server.enqueue(
        Reply.json(
            400,
            "{\"size\":1,\"uuid\":\"u-1\",\"errors\":[{\"code\":\"INVALID_EMAIL\","
                + "\"message\":\"jane.secret@example.com is not valid\"}]}"));
    assertThatThrownBy(() -> client.realtime().validate(EMAIL, RealtimeMode.STANDARD))
        .isInstanceOfSatisfying(
            BadRequestException.class,
            e -> {
              assertThat(e.httpStatus()).isEqualTo(400);
              assertThat(e.codes()).containsExactly("INVALID_EMAIL");
              assertThat(e.getMessage()).doesNotContain(EMAIL);
              assertThat(e.toString()).doesNotContain(EMAIL);
              assertThat(e.messages()).noneMatch(m -> m.contains(EMAIL));
            });
    assertThat(server.requestCount()).isEqualTo(1);
  }

  @Test
  void connectionAndTimeoutMessagesDoNotContainTheEmail() {
    server.fallback(Reply.dropConnection());
    assertThatThrownBy(() -> client.realtime().validate(EMAIL, RealtimeMode.STANDARD))
        .satisfies(
            e -> {
              assertThat(e.getMessage()).doesNotContain(EMAIL).doesNotContain("jane.secret");
              assertThat(e.toString()).doesNotContain("jane.secret");
              assertThat(e.getCause()).isNull();
            });
  }

  @Test
  void blankOrNullEmailOrModeFailsLocallyBeforeAnyRequest() {
    assertThatThrownBy(() -> client.realtime().validate(null, RealtimeMode.STANDARD))
        .isInstanceOf(BadRequestException.class);
    assertThatThrownBy(() -> client.realtime().validate("  ", RealtimeMode.STANDARD))
        .isInstanceOf(BadRequestException.class);
    assertThatThrownBy(() -> client.realtime().validate(EMAIL, null))
        .isInstanceOf(BadRequestException.class);
    assertThat(server.requestCount()).isZero();
  }
}
