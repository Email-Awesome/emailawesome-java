package com.emailawesome.sdk;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.emailawesome.sdk.StubServer.Reply;
import com.emailawesome.sdk.errors.RateLimitedException;
import com.emailawesome.sdk.model.AccountStatus;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Account behaviour test gaps. */
class AccountGapsTest {

  /** The TopUpQuote of the OpenAPI contract, every field. */
  private static final String WIRE =
      "{\"id\":\"w1\",\"balance\":1250,\"last_modification_date\":null,\"subscription\":null,"
          + "\"top_up\":{\"enabled\":true,\"price_per_thousand_cents\":420,\"min_credits\":1000,"
          + "\"step\":1000,\"purchased_balance\":5000}}";

  private StubServer server;
  private EmailAwesomeClient client;
  private final List<Long> sleeps = Collections.synchronizedList(new ArrayList<>());

  @BeforeEach
  void setUp() {
    server = new StubServer();
    client =
        EmailAwesomeClient.builder()
            .apiKey("ea_test_key_123")
            .baseUrl(server.baseUrl())
            .sleeper(sleeps::add)
            .jitter(() -> 0)
            .build();
  }

  @AfterEach
  void tearDown() {
    client.close();
    server.close();
  }

  @Test
  void theRealTopUpQuoteWireShapeIsExposedUnchanged() {
    server.enqueue(Reply.json(200, WIRE));
    final AccountStatus s = client.account().status();
    assertThat(s.getTopUp())
        .containsEntry("enabled", true)
        .containsEntry("price_per_thousand_cents", 420)
        .containsEntry("min_credits", 1000)
        .containsEntry("step", 1000)
        .containsEntry("purchased_balance", 5000)
        .hasSize(5);
    assertThat(s.getBalance()).isEqualTo(1250L);
  }

  @Test
  void theDisabledTopUpQuoteHasOnlyEnabled() {
    server.enqueue(Reply.json(200, "{\"balance\":1,\"top_up\":{\"enabled\":false}}"));
    assertThat(client.account().status().getTopUp()).containsOnlyKeys("enabled");
  }

  @ParameterizedTest
  @ValueSource(ints = {429, 503})
  void aRetryAfterHeaderIsHonouredOnTheSafeRetry(int status) {
    server.enqueue(Reply.json(status, "{}").header("Retry-After", "2"), Reply.json(200, WIRE));
    assertThat(client.account().status().getBalance()).isEqualTo(1250L);
    assertThat(sleeps).containsExactly(2000L);
    assertThat(server.requestCount()).isEqualTo(2);
  }

  @Test
  void anExhausted429CarriesTheRetryAfterOfTheLastReply() {
    try (EmailAwesomeClient c =
        EmailAwesomeClient.builder()
            .apiKey("ea_test_key_123")
            .baseUrl(server.baseUrl())
            .maxRetries(1)
            .sleeper(sleeps::add)
            .jitter(() -> 0)
            .build()) {
      server.fallback(Reply.json(429, "{}").header("Retry-After", "7"));
      assertThatThrownBy(() -> c.account().status())
          .isInstanceOfSatisfying(
              RateLimitedException.class,
              e -> assertThat(e.retryAfter()).isEqualTo(java.util.Optional.of(Duration.ofSeconds(7))));
      assertThat(server.requestCount()).isEqualTo(2);
    }
  }
}
