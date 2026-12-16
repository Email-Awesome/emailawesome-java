package com.emailawesome.sdk;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.emailawesome.sdk.StubServer.Reply;
import com.emailawesome.sdk.errors.ApiException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Integers are judged by value, so a number with an absurd exponent must be rejected quickly as a
 * malformed body, never expanded into a huge integer, wrapped around, or accepted. (A tiny negative exponent
 * underflows to zero in a double; whether that counts as zero is a cross-SDK ruling, not pinned
 * here.)
 */
class ExtremeExponentTest {

  private StubServer server;
  private EmailAwesomeClient client;

  @BeforeEach
  void setUp() {
    server = new StubServer();
    client =
        EmailAwesomeClient.builder()
            .apiKey("ea_test_key_123")
            .baseUrl(server.baseUrl())
            .sleeper(d -> {})
            .jitter(() -> 0)
            .build();
  }

  @AfterEach
  void tearDown() {
    client.close();
    server.close();
  }

  @ParameterizedTest(name = "balance {0}")
  @ValueSource(
      strings = {
        "1E+500000000",
        "1E+2147483647",
        "0.5E+2147483647",
        "-1E+2147483647"
      })
  @Timeout(5)
  void extremeExponentBalanceIsMalformedAndFast(final String text) {
    server.enqueue(Reply.json(200, "{\"balance\":" + text + "}"));
    assertThatThrownBy(() -> client.account().status())
        .isInstanceOf(ApiException.class)
        .satisfies(t -> assertThat(t.getClass()).isEqualTo(ApiException.class));
  }

  @ParameterizedTest(name = "zero balance {0}")
  @ValueSource(strings = {"0", "0.0", "0E+20", "0E-20", "-0"})
  void zeroInAnyNotationIsZero(final String text) {
    server.enqueue(Reply.json(200, "{\"balance\":" + text + "}"));
    assertThat(client.account().status().getBalance()).isZero();
  }
}
