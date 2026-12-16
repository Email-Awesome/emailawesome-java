package com.emailawesome.sdk;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.emailawesome.sdk.StubServer.Reply;
import com.emailawesome.sdk.errors.AuthenticationException;
import com.emailawesome.sdk.errors.ConnectionException;
import com.emailawesome.sdk.errors.ServerException;
import com.emailawesome.sdk.model.AccountStatus;
import com.emailawesome.sdk.model.Subscription;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Interface that the implementation must provide:
 *
 * <pre>
 * EmailAwesomeClient#account() : Account                  // public
 *   AccountStatus status()                                // public; GET /api/billing/me; retried as safe
 * com.emailawesome.sdk.model.AccountStatus                // immutable, getters nullable
 *   getBalance() : Long                                   // integer credits
 *   getSubscription() : Subscription                      // null when null or absent
 *   getTopUp() : Map&lt;String,Object&gt;                       // opaque, unmodifiable; null when absent
 *   raw() : unmodifiable Map&lt;String,Object&gt; (unknown fields kept)
 * com.emailawesome.sdk.model.Subscription                 // immutable, getters nullable
 *   getId() : String
 *   getPlan() : Map&lt;String,Object&gt;                        // opaque, unmodifiable; null when absent
 *   getNextRenewalDate() : String                         // raw date-time text as sent
 *   getCancelAtPeriodEnd() : Boolean
 *   getCancelAt() : String                                // raw date-time text as sent
 *   raw() : unmodifiable Map&lt;String,Object&gt;
 * </pre>
 */
class AccountTest {

  private static final String KEY = "ea_test_key_123";
  private static final String PATH = "/api/billing/me";
  private static final String WIRE =
      "{\"id\":\"w1\",\"balance\":1250,\"last_modification_date\":\"2026-11-01T10:00:00Z\","
          + "\"subscription\":{\"id\":\"sub_1\",\"plan\":{\"name\":\"pro\",\"credits\":5000,"
          + "\"nested\":{\"a\":[1,2]}},\"next_renewal_date\":\"2026-12-01T00:00:00Z\","
          + "\"cancel_at_period_end\":true,\"cancel_at\":\"2026-12-01T00:00:00Z\",\"future\":1},"
          + "\"top_up\":{\"enabled\":true,\"price\":900},\"brand_new\":\"x\"}";

  private StubServer server;
  private EmailAwesomeClient client;
  private final List<Long> sleeps = Collections.synchronizedList(new ArrayList<>());

  @BeforeEach
  void setUp() {
    server = new StubServer();
    client =
        EmailAwesomeClient.builder()
            .apiKey(KEY)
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
  void getsBillingMeWithTheApiKeyHeader() {
    server.enqueue(Reply.json(200, WIRE));
    client.account().status();

    assertThat(server.requestCount()).isEqualTo(1);
    final StubServer.Captured c = server.requests().get(0);
    assertThat(c.method).isEqualTo("GET");
    assertThat(c.path).isEqualTo(PATH);
    assertThat(c.headers.get("x-api-key")).isEqualTo(KEY);
  }

  @Test
  void statusIsTypedWithBalanceSubscriptionAndOpaqueTopUp() {
    server.enqueue(Reply.json(200, WIRE));
    final AccountStatus s = client.account().status();

    assertThat(s.getBalance()).isEqualTo(1250L);
    final Subscription sub = s.getSubscription();
    assertThat(sub).isNotNull();
    assertThat(sub.getId()).isEqualTo("sub_1");
    assertThat(sub.getNextRenewalDate()).isEqualTo("2026-12-01T00:00:00Z");
    assertThat(sub.getCancelAtPeriodEnd()).isEqualTo(Boolean.TRUE);
    assertThat(sub.getCancelAt()).isEqualTo("2026-12-01T00:00:00Z");
    assertThat(sub.getPlan().get("name")).isEqualTo("pro");
    assertThat(sub.getPlan().get("credits")).isEqualTo(5000);
    assertThat(sub.getPlan()).containsKey("nested");
    assertThatThrownBy(() -> sub.getPlan().put("x", "y"))
        .isInstanceOf(UnsupportedOperationException.class);
    assertThat(s.getTopUp().get("enabled")).isEqualTo(Boolean.TRUE);
    assertThat(s.getTopUp().get("price")).isEqualTo(900);
    assertThatThrownBy(() -> s.getTopUp().put("x", "y"))
        .isInstanceOf(UnsupportedOperationException.class);
  }

  @Test
  void unknownFieldsAreToleratedAndKeptInRaw() {
    server.enqueue(Reply.json(200, WIRE));
    final AccountStatus s = client.account().status();

    assertThat(s.raw().get("brand_new")).isEqualTo("x");
    assertThat(s.raw().get("id")).isEqualTo("w1");
    assertThat(s.getSubscription().raw().get("future")).isEqualTo(1);
    assertThatThrownBy(() -> s.raw().put("x", "y"))
        .isInstanceOf(UnsupportedOperationException.class);
    assertThatThrownBy(() -> s.getSubscription().raw().put("x", "y"))
        .isInstanceOf(UnsupportedOperationException.class);
  }

  @Test
  void subscriptionNullIsNull() {
    server.enqueue(Reply.json(200, "{\"balance\":0,\"subscription\":null}"));
    final AccountStatus s = client.account().status();

    assertThat(s.getBalance()).isEqualTo(0L);
    assertThat(s.getSubscription()).isNull();
  }

  @Test
  void subscriptionAbsentIsNullAndTopUpAbsentIsNull() {
    server.enqueue(Reply.json(200, "{\"balance\":7}"));
    final AccountStatus s = client.account().status();

    assertThat(s.getBalance()).isEqualTo(7L);
    assertThat(s.getSubscription()).isNull();
    assertThat(s.getTopUp()).isNull();
  }

  @Test
  void subscriptionWithNullDatesAndAbsentPlanGivesNulls() {
    server.enqueue(
        Reply.json(
            200,
            "{\"balance\":1,\"subscription\":{\"id\":\"s\",\"next_renewal_date\":null,"
                + "\"cancel_at\":null}}"));
    final Subscription sub = client.account().status().getSubscription();

    assertThat(sub.getId()).isEqualTo("s");
    assertThat(sub.getNextRenewalDate()).isNull();
    assertThat(sub.getCancelAt()).isNull();
    assertThat(sub.getCancelAtPeriodEnd()).isNull();
    assertThat(sub.getPlan()).isNull();
  }

  @ParameterizedTest
  @ValueSource(ints = {429, 502, 503, 504})
  void retriedAsSafeOnTransientStatuses(int status) {
    server.enqueue(Reply.json(status, "{}"), Reply.json(200, WIRE));
    final AccountStatus s = client.account().status();

    assertThat(s.getBalance()).isEqualTo(1250L);
    assertThat(server.requestCount()).isEqualTo(2);
    assertThat(sleeps).hasSize(1);
  }

  @Test
  void retriedAsSafeOnAConnectionError() {
    server.enqueue(Reply.dropConnection(), Reply.json(200, WIRE));
    final AccountStatus s = client.account().status();

    assertThat(s.getBalance()).isEqualTo(1250L);
    assertThat(server.requestCount()).isEqualTo(2);
  }

  @Test
  void persistentConnectionErrorStopsAfterThreeRetries() {
    server.fallback(Reply.dropConnection());
    assertThatThrownBy(() -> client.account().status()).isInstanceOf(ConnectionException.class);
    assertThat(server.requestCount()).isEqualTo(4);
  }

  @Test
  void a500IsNotRetried() {
    server.fallback(Reply.json(500, "{\"errors\":[{\"code\":\"X\",\"message\":\"m\"}]}"));
    assertThatThrownBy(() -> client.account().status()).isInstanceOf(ServerException.class);
    assertThat(server.requestCount()).isEqualTo(1);
    assertThat(sleeps).isEmpty();
  }

  @ParameterizedTest
  @ValueSource(ints = {401, 403})
  void authFailuresAreAuthenticationExceptionAndNotRetried(int status) {
    server.fallback(Reply.json(status, "{\"message\":\"Forbidden\"}"));
    assertThatThrownBy(() -> client.account().status())
        .isInstanceOf(AuthenticationException.class);
    assertThat(server.requestCount()).isEqualTo(1);
    assertThat(sleeps).isEmpty();
  }

  @ParameterizedTest
  @ValueSource(ints = {401, 403, 500, 503})
  void theApiKeyNeverAppearsInErrorMessages(int status) {
    // Echo the key in the body to prove it is redacted from the exception text.
    server.fallback(Reply.json(status, "{\"message\":\"bad key " + KEY + "\"}"));
    assertThatThrownBy(() -> client.account().status())
        .satisfies(
            e -> {
              assertThat(String.valueOf(e.getMessage())).doesNotContain(KEY);
              assertThat(e.toString()).doesNotContain(KEY);
            });
  }

  @Test
  void theApiKeyNeverAppearsInAConnectionErrorMessage() {
    server.fallback(Reply.dropConnection());
    assertThatThrownBy(() -> client.account().status())
        .satisfies(e -> assertThat(String.valueOf(e.getMessage())).doesNotContain(KEY));
  }

  @Test
  void rawIsTheOnlyMapTypeExposedAsUnmodifiable() {
    server.enqueue(Reply.json(200, WIRE));
    final Map<String, Object> raw = client.account().status().raw();
    assertThat(raw).containsKeys("id", "balance", "subscription", "top_up");
  }
}
