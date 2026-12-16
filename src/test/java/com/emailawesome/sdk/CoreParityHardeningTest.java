package com.emailawesome.sdk;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.emailawesome.sdk.StubServer.Reply;
import com.emailawesome.sdk.errors.ApiException;
import com.emailawesome.sdk.errors.ConfigurationException;
import com.emailawesome.sdk.errors.RateLimitedException;
import com.emailawesome.sdk.errors.TimeoutException;
import com.emailawesome.sdk.model.Callback;
import com.emailawesome.sdk.model.CreateValidationRequest;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Java core parity hardening (the Python and Node SDKs). Covers Retry-After HTTP-date,
 * API key character validation, base URL query/fragment/userinfo, safe-operation timeout retry and
 * rawBody()/messages() redaction.
 */
class CoreParityHardeningTest {

  private static final String KEY = "ea_test_key_123";
  private final List<Long> sleeps = Collections.synchronizedList(new ArrayList<>());

  private EmailAwesomeClient client(StubServer stub, int maxRetries, Duration timeout) {
    return EmailAwesomeClient.builder()
        .env(name -> null)
        .apiKey(KEY)
        .baseUrl(stub.baseUrl())
        .maxRetries(maxRetries)
        .timeout(timeout)
        .sleeper(sleeps::add)
        .jitter(() -> 1.0)
        .build();
  }

  private static String httpDate(long secondsFromNow) {
    return DateTimeFormatter.RFC_1123_DATE_TIME.format(
        ZonedDateTime.now(ZoneOffset.UTC).plusSeconds(secondsFromNow));
  }

  // --- 1. Retry-After ---

  @Test
  void retryAfterSecondsFormStillHonoured() {
    try (StubServer stub = new StubServer();
        EmailAwesomeClient c = client(stub, 3, Duration.ofSeconds(5))) {
      stub.enqueue(Reply.json(503, "{}").header("Retry-After", "2"), Reply.json(200, "{}"));
      c.send("GET", "/x", null, true);
      assertThat(sleeps).containsExactly(2000L);
    }
  }

  @Test
  void retryAfterHttpDateIsHonouredOnSafeRetry() {
    try (StubServer stub = new StubServer();
        EmailAwesomeClient c = client(stub, 3, Duration.ofSeconds(5))) {
      stub.enqueue(
          Reply.json(503, "{}").header("Retry-After", httpDate(6)), Reply.json(200, "{}"));
      c.send("GET", "/x", null, true);
      assertThat(sleeps).hasSize(1);
      // Honoured (not the 500 ms jittered backoff): about 6 s minus second truncation and latency.
      assertThat(sleeps.get(0)).isBetween(3000L, 6000L);
    }
  }

  @Test
  void retryAfterHttpDateFarInTheFutureIsCappedAtEightSeconds() {
    try (StubServer stub = new StubServer();
        EmailAwesomeClient c = client(stub, 3, Duration.ofSeconds(5))) {
      stub.enqueue(
          Reply.json(429, "{}").header("Retry-After", httpDate(3600)), Reply.json(200, "{}"));
      c.send("GET", "/x", null, true);
      assertThat(sleeps).containsExactly(8000L);
    }
  }

  @Test
  void rateLimitedRetryAfterHttpDateIsNotCappedOnCallerVisibleError() {
    final Instant when = Instant.now().plusSeconds(3600).truncatedTo(ChronoUnit.SECONDS);
    final String date = DateTimeFormatter.RFC_1123_DATE_TIME.format(when.atZone(ZoneOffset.UTC));
    try (StubServer stub = new StubServer();
        EmailAwesomeClient c = client(stub, 3, Duration.ofSeconds(5))) {
      stub.enqueue(Reply.json(429, "{}").header("Retry-After", date));
      assertThatThrownBy(() -> c.send("POST", "/x", "{}", false))
          .isInstanceOfSatisfying(
              RateLimitedException.class,
              e -> {
                assertThat(e.retryAfter()).isPresent();
                assertThat(e.retryAfter().get().toMillis()).isBetween(3_595_000L, 3_605_000L);
              });
      assertThat(sleeps).isEmpty();
    }
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "Wed, 21 Oct 2015 07:28:00 GMT", // past
        "Wed, 32 Foo 2026 99:99:99 GMT", // invalid
        "tomorrow-ish"
      })
  void pastOrInvalidRetryAfterDateFallsBackToNormalBackoff(String value) {
    try (StubServer stub = new StubServer();
        EmailAwesomeClient c = client(stub, 3, Duration.ofSeconds(5))) {
      stub.enqueue(Reply.json(503, "{}").header("Retry-After", value), Reply.json(200, "{}"));
      c.send("GET", "/x", null, true);
      assertThat(sleeps).containsExactly(500L);
    }
  }

  // --- 2. API key characters ---

  @ParameterizedTest
  @ValueSource(strings = {"ea_key\u0001abc", "ea_key\nabc", "ea_kéy_abc", "ea_key_日本語", "ea_key\u0000abc"})
  void invalidKeyCharactersRejectedAtBuildWithoutRequestOrLeak(String key) {
    try (StubServer stub = new StubServer()) {
      assertThatThrownBy(
              () ->
                  EmailAwesomeClient.builder()
                      .env(n -> null)
                      .apiKey(key)
                      .baseUrl(stub.baseUrl())
                      .build())
          .isInstanceOf(ConfigurationException.class)
          .satisfies(
              e -> {
                assertThat(e.getMessage()).doesNotContain(key).doesNotContain("ea_key");
                assertThat(e.toString()).doesNotContain("ea_key");
              });
      assertThat(stub.requestCount()).isZero();
    }
  }

  // --- 3. Base URL ---

  @ParameterizedTest
  @ValueSource(
      strings = {
        "https://api.example.com?x=1",
        "https://api.example.com/?x=1",
        "https://api.example.com#frag",
        "https://api.example.com/path#frag",
        "https://user@api.example.com",
        "https://user:pass@api.example.com",
        "http://user:pass@localhost:4010",
        "http://localhost:4010?x=1",
        "http://localhost:4010#f"
      })
  void baseUrlWithQueryFragmentOrUserinfoIsRejected(String url) {
    assertThatThrownBy(
            () -> EmailAwesomeClient.builder().env(n -> null).apiKey(KEY).baseUrl(url).build())
        .isInstanceOf(ConfigurationException.class)
        .satisfies(e -> assertThat(e.toString()).doesNotContain("pass").doesNotContain(KEY));
  }

  // --- 4. Timeout on safe vs unsafe operations ---

  @Test
  void timeoutOnSafeOperationIsRetriedThenThrowsTimeoutWithOutcomeKnown() {
    try (StubServer stub = new StubServer();
        EmailAwesomeClient c = client(stub, 2, Duration.ofMillis(200))) {
      stub.fallback(Reply.json(200, "{}").delay(1500));
      assertThatThrownBy(() -> c.validations().get("v-1"))
          .isInstanceOfSatisfying(
              TimeoutException.class, e -> assertThat(e.outcomeUnknown()).isFalse());
      assertThat(stub.requestCount()).isEqualTo(3); // 1 + 2 retries
      assertThat(sleeps).containsExactly(500L, 1000L);
    }
  }

  @Test
  void accountStatusTimeoutIsRetriedAndCanSucceed() {
    try (StubServer stub = new StubServer();
        EmailAwesomeClient c = client(stub, 2, Duration.ofMillis(200))) {
      stub.enqueue(
          Reply.json(200, "{}").delay(1500),
          Reply.json(200, "{\"id\":\"w1\",\"balance\":1}"));
      assertThat(c.account().status()).isNotNull();
      assertThat(stub.requestCount()).isEqualTo(2);
      assertThat(sleeps).containsExactly(500L);
    }
  }

  @Test
  void accountStatusTimeoutAfterExhaustionHasOutcomeKnown() {
    try (StubServer stub = new StubServer();
        EmailAwesomeClient c = client(stub, 1, Duration.ofMillis(200))) {
      stub.fallback(Reply.json(200, "{}").delay(1500));
      assertThatThrownBy(() -> c.account().status())
          .isInstanceOfSatisfying(
              TimeoutException.class, e -> assertThat(e.outcomeUnknown()).isFalse());
      assertThat(stub.requestCount()).isEqualTo(2);
    }
  }

  @Test
  void timeoutOnUnsafeOperationIsNotRetriedAndOutcomeIsUnknown() {
    try (StubServer stub = new StubServer();
        EmailAwesomeClient c = client(stub, 3, Duration.ofMillis(200))) {
      stub.fallback(Reply.json(200, "{}").delay(1500));
      assertThatThrownBy(
              () ->
                  c.validations()
                      .create(CreateValidationRequest.builder().email("jane@example.com").build()))
          .isInstanceOfSatisfying(
              TimeoutException.class, e -> assertThat(e.outcomeUnknown()).isTrue());
      assertThat(stub.requestCount()).isEqualTo(1);
      assertThat(sleeps).isEmpty();
    }
  }

  // --- 5. rawBody()/messages() redaction pinned ---

  @Test
  void echoedKeyEmailAndCallbackHeaderAreRedactedInRawBodyAndMessages() {
    final String secretHeader = "cb-secret-value-9876";
    final String body =
        "{\"size\":1,\"uuid\":\"u\",\"errors\":[{\"code\":\"c\",\"message\":\"bad "
            + KEY
            + " for jane.doe@example.com header "
            + secretHeader
            + "\",\"trace\":\"t\"}]}";
    try (StubServer stub = new StubServer();
        EmailAwesomeClient c = client(stub, 0, Duration.ofSeconds(5))) {
      stub.enqueue(Reply.json(400, body));
      final Map<String, String> headers = new LinkedHashMap<>();
      headers.put("X-Hook-Token", secretHeader);
      final Callback cb =
          Callback.builder().url("https://hooks.example.com/cb").headers(headers).build();
      assertThatThrownBy(
              () ->
                  c.validations()
                      .create(
                          CreateValidationRequest.builder()
                              .email("jane.doe@example.com")
                              .callback(cb)
                              .build()))
          .isInstanceOfSatisfying(
              ApiException.class,
              e -> {
                final String all = e.rawBody() + "|" + String.join("|", e.messages());
                assertThat(all)
                    .doesNotContain(KEY)
                    .doesNotContain("jane.doe")
                    .doesNotContain("example.com")
                    .doesNotContain(secretHeader);
                assertThat(e.rawBody()).contains("[EMAIL]");
                assertThat(e.messages()).hasSize(1);
                assertThat(e.messages().get(0)).contains("[EMAIL]");
                assertThat(e.rawBody()).doesNotContain(KEY).doesNotContain(secretHeader);
                assertThat(String.join("|", e.messages()))
                    .doesNotContain(KEY)
                    .doesNotContain(secretHeader);
              });
    }
  }
}
