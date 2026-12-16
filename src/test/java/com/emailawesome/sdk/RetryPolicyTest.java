package com.emailawesome.sdk;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.emailawesome.sdk.StubServer.Reply;
import com.emailawesome.sdk.errors.RateLimitedException;
import com.emailawesome.sdk.errors.ServerException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.DoubleSupplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Retry policy: at most maxRetries (default 3) retries, exponential backoff base 500 ms, factor 2, cap
 * 8 s, full jitter (sleep = jitter() * min(cap, base * 2^attempt)), Retry-After honoured up to the
 * cap (used as is, not jittered). Sleeps are recorded through the package-private sleeper hook.
 */
class RetryPolicyTest {

  private final List<Long> sleeps = Collections.synchronizedList(new ArrayList<>());

  private EmailAwesomeClient client(StubServer stub, DoubleSupplier jitter, int maxRetries) {
    return EmailAwesomeClient.builder()
        .env(name -> null)
        .apiKey("k")
        .baseUrl(stub.baseUrl())
        .maxRetries(maxRetries)
        .sleeper(sleeps::add)
        .jitter(jitter)
        .build();
  }

  @ParameterizedTest
  @ValueSource(ints = {429, 502, 503, 504})
  void safeRequestIsRetriedOnRetryableStatusThenSucceeds(int status) {
    try (StubServer stub = new StubServer();
        EmailAwesomeClient client = client(stub, () -> 1.0, 3)) {
      stub.enqueue(Reply.json(status, "{}"), Reply.json(status, "{}"), Reply.json(200, "{\"ok\":true}"));
      final EmailAwesomeClient.RawResponse res = client.send("GET", "/api/billing/me", null, true);
      assertThat(res.status()).isEqualTo(200);
      assertThat(stub.requestCount()).isEqualTo(3);
      assertThat(sleeps).containsExactly(500L, 1000L);
    }
  }

  @Test
  void safeRequestGivesUpAfterThreeRetriesWithTheLastError() {
    try (StubServer stub = new StubServer();
        EmailAwesomeClient client = client(stub, () -> 1.0, 3)) {
      stub.fallback(Reply.json(503, "{\"message\":\"unavailable\"}"));
      assertThatThrownBy(() -> client.send("GET", "/api/billing/me", null, true))
          .isInstanceOf(ServerException.class);
      assertThat(stub.requestCount()).isEqualTo(4); // 1 + 3 retries
      assertThat(sleeps).containsExactly(500L, 1000L, 2000L);
    }
  }

  @Test
  void exhaustedRateLimitSurfacesRateLimitedException() {
    try (StubServer stub = new StubServer();
        EmailAwesomeClient client = client(stub, () -> 0.0, 3)) {
      stub.fallback(Reply.json(429, "{}"));
      assertThatThrownBy(() -> client.send("GET", "/x", null, true))
          .isInstanceOf(RateLimitedException.class);
      assertThat(stub.requestCount()).isEqualTo(4);
    }
  }

  @Test
  void nonRetryableStatusesAreNotRetriedEvenWhenSafe() {
    try (StubServer stub = new StubServer();
        EmailAwesomeClient client = client(stub, () -> 1.0, 3)) {
      for (final int status : new int[] {400, 401, 403, 404, 409, 500}) {
        stub.enqueue(Reply.json(status, "{}"));
        final int before = stub.requestCount();
        assertThatThrownBy(() -> client.send("GET", "/x", null, true));
        assertThat(stub.requestCount() - before).as("status %d", status).isEqualTo(1);
      }
      assertThat(sleeps).isEmpty();
    }
  }

  @Test
  void unsafeRequestsAreNeverRetried() {
    for (final int status : new int[] {429, 502, 503, 504}) {
      try (StubServer stub = new StubServer();
          EmailAwesomeClient client = client(stub, () -> 1.0, 3)) {
        stub.fallback(Reply.json(status, "{}"));
        assertThatThrownBy(
            () -> client.send("POST", "/api/validations/email_validation", "{}", false));
        assertThat(stub.requestCount()).as("status %d", status).isEqualTo(1);
      }
    }
    assertThat(sleeps).isEmpty();
  }

  @Test
  void backoffGrowsExponentiallyAndIsCappedAtEightSeconds() {
    try (StubServer stub = new StubServer();
        EmailAwesomeClient client = client(stub, () -> 1.0, 6)) {
      stub.fallback(Reply.json(503, "{}"));
      assertThatThrownBy(() -> client.send("GET", "/x", null, true));
      assertThat(sleeps).containsExactly(500L, 1000L, 2000L, 4000L, 8000L, 8000L);
    }
  }

  @Test
  void fullJitterScalesTheCeilingFromZeroToOne() {
    try (StubServer stub = new StubServer();
        EmailAwesomeClient client = client(stub, () -> 0.5, 3)) {
      stub.fallback(Reply.json(503, "{}"));
      assertThatThrownBy(() -> client.send("GET", "/x", null, true));
      assertThat(sleeps).containsExactly(250L, 500L, 1000L);
    }
    sleeps.clear();
    try (StubServer stub = new StubServer();
        EmailAwesomeClient client = client(stub, () -> 0.0, 3)) {
      stub.fallback(Reply.json(503, "{}"));
      assertThatThrownBy(() -> client.send("GET", "/x", null, true));
      assertThat(sleeps).containsExactly(0L, 0L, 0L);
    }
  }

  @Test
  void retryAfterSecondsIsHonouredInsteadOfBackoff() {
    try (StubServer stub = new StubServer();
        EmailAwesomeClient client = client(stub, () -> 0.0, 3)) {
      stub.enqueue(Reply.json(429, "{}").header("Retry-After", "3"), Reply.json(200, "{}"));
      client.send("GET", "/x", null, true);
      assertThat(sleeps).containsExactly(3000L);
    }
  }

  @Test
  void retryAfterIsCappedAtEightSeconds() {
    try (StubServer stub = new StubServer();
        EmailAwesomeClient client = client(stub, () -> 0.0, 3)) {
      stub.enqueue(Reply.json(503, "{}").header("Retry-After", "120"), Reply.json(200, "{}"));
      client.send("GET", "/x", null, true);
      assertThat(sleeps).containsExactly(8000L);
    }
  }

  @Test
  void ioFailureOnSafeRequestIsRetried() {
    try (StubServer stub = new StubServer();
        EmailAwesomeClient client = client(stub, () -> 1.0, 3)) {
      stub.enqueue(Reply.dropConnection(), Reply.json(200, "{\"ok\":true}"));
      assertThat(client.send("GET", "/x", null, true).status()).isEqualTo(200);
      assertThat(stub.requestCount()).isEqualTo(2);
      assertThat(sleeps).containsExactly(500L);
    }
  }

  @Test
  void maxRetriesZeroDisablesRetries() {
    try (StubServer stub = new StubServer();
        EmailAwesomeClient client = client(stub, () -> 1.0, 0)) {
      stub.fallback(Reply.json(503, "{}"));
      assertThatThrownBy(() -> client.send("GET", "/x", null, true))
          .isInstanceOf(ServerException.class);
      assertThat(stub.requestCount()).isEqualTo(1);
      assertThat(sleeps).isEmpty();
    }
  }

  @Test
  void retriedRequestsResendTheSameBodyAndHeaders() {
    try (StubServer stub = new StubServer();
        EmailAwesomeClient client = client(stub, () -> 0.0, 3)) {
      stub.enqueue(Reply.json(503, "{}"), Reply.json(200, "{}"));
      client.send("POST", "/api/validations/lists/1/export", "{\"statuses\":[\"VALID\"]}", true);
      assertThat(stub.requests()).hasSize(2);
      for (final StubServer.Captured r : stub.requests()) {
        assertThat(r.body).isEqualTo("{\"statuses\":[\"VALID\"]}");
        assertThat(r.headers.get("x-api-key")).isEqualTo("k");
      }
    }
  }

  @Test
  void parseRetryAfterHttpDateIsNotCapped() {
    final java.time.Instant now = java.time.Instant.parse("2026-01-01T00:00:00Z");
    final String date = "Thu, 01 Jan 2026 01:00:00 GMT";
    assertThat(RetryPolicy.parseRetryAfter(date, now))
        .isEqualTo(java.time.Duration.ofMillis(3_600_000));
  }

  @Test
  void parseRetryAfterSecondsFormIsNotCapped() {
    final java.time.Instant now = java.time.Instant.parse("2026-01-01T00:00:00Z");
    assertThat(RetryPolicy.parseRetryAfter("3600", now))
        .isEqualTo(java.time.Duration.ofMillis(3_600_000));
  }
}
