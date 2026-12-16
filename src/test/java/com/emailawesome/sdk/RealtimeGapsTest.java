package com.emailawesome.sdk;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.emailawesome.sdk.StubServer.Reply;
import com.emailawesome.sdk.errors.ApiException;
import com.emailawesome.sdk.errors.BadRequestException;
import com.emailawesome.sdk.errors.ServerException;
import com.emailawesome.sdk.errors.TimeoutException;
import com.emailawesome.sdk.model.RealtimeMode;
import java.time.Duration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Realtime behaviour test gaps. */
class RealtimeGapsTest {

  private static final String EMAIL = "jane.secret@example.com";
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
            .realtimeTimeouts(Duration.ofMillis(200), Duration.ofMillis(200))
            .build();
  }

  @AfterEach
  void tearDown() {
    client.close();
    server.close();
  }

  @Test
  void aTimeoutToStringHasNoEmailAndNoCause() {
    server.fallback(Reply.json(200, "{}").delay(1500));
    assertThatThrownBy(() -> client.realtime().validate(EMAIL, RealtimeMode.STANDARD))
        .isInstanceOf(TimeoutException.class)
        .satisfies(
            t -> {
              assertThat(t.toString()).doesNotContain(EMAIL).doesNotContain("jane.secret");
              assertThat(t.toString()).contains("TimeoutException");
              assertThat(t.getCause()).isNull();
            });
  }

  @Test
  void aPlainText5xxEchoingTheEmailIsRedactedEverywhere() {
    server.enqueue(Reply.text(502, "bad gateway for " + EMAIL + " try later"));
    assertThatThrownBy(() -> client.realtime().validate(EMAIL, RealtimeMode.STANDARD))
        .isInstanceOfSatisfying(
            ServerException.class,
            e -> {
              assertThat(e.outcomeUnknown()).isTrue();
              final String all =
                  e.getMessage() + "|" + e + "|" + e.rawBody() + "|" + e.messages();
              assertThat(all).doesNotContain("jane.secret").doesNotContain("example.com");
              assertThat(e.rawBody()).contains("[EMAIL]");
            });
    assertThat(server.requestCount()).isEqualTo(1);
  }

  @ParameterizedTest
  @ValueSource(ints = {301, 302, 307, 308})
  void a3xxIsAnApiExceptionWithThatStatusAndIsNotFollowed(int status) {
    server.enqueue(
        Reply.text(status, "moved " + EMAIL).header("Location", server.baseUrl() + "/elsewhere"));
    assertThatThrownBy(() -> client.realtime().validate(EMAIL, RealtimeMode.STANDARD))
        .isExactlyInstanceOf(ApiException.class)
        .satisfies(
            t -> {
              final ApiException e = (ApiException) t;
              assertThat(e.httpStatus()).isEqualTo(status);
              assertThat(e.getMessage() + e.rawBody()).doesNotContain("jane.secret");
            });
    assertThat(server.requestCount()).isEqualTo(1);
  }

  // the input is a redaction secret even when it is not an address.
  @Test
  void aNonAddressInputIsRedactedInErrorTextBecauseItIsPassedAsASecret() {
    final String input = "not-an-address-9z";
    server.enqueue(
        Reply.json(
            400,
            "{\"size\":1,\"uuid\":\"u\",\"errors\":[{\"code\":\"C\",\"message\":\"bad input "
                + input
                + " here\"}]}"));
    assertThatThrownBy(() -> client.realtime().validate(input, RealtimeMode.STANDARD))
        .isInstanceOfSatisfying(
            BadRequestException.class,
            e -> {
              final String all = e.getMessage() + "|" + e + "|" + e.rawBody() + "|" + e.messages();
              assertThat(all).doesNotContain(input).doesNotContain("not-an-address");
              assertThat(all).contains("[REDACTED]");
            });
  }

  @ParameterizedTest
  @ValueSource(strings = {"\u0085", " \u0085 ", "\u0085\u0085"})
  void aNextLineOnlyEmailIsBlankAndRejectedLocally(String email) {
    assertThatThrownBy(() -> client.realtime().validate(email, RealtimeMode.STANDARD))
        .isInstanceOf(BadRequestException.class);
    assertThatThrownBy(() -> client.realtime().validate(email, RealtimeMode.EXTENDED))
        .isInstanceOf(BadRequestException.class);
    assertThat(server.requestCount()).isZero();
  }

  @ParameterizedTest
  @ValueSource(strings = {"﻿", " ﻿ ", "​"})
  void aByteOrderMarkOrZeroWidthOnlyEmailIsNotBlankAndIsSent(String email) {
    server.enqueue(Reply.json(200, "{\"email_address\":\"x\",\"status\":\"COMPLETE\"}"));
    client.realtime().validate(email, RealtimeMode.STANDARD);
    assertThat(server.requestCount()).isEqualTo(1);
  }

  // null/absent lists are empty; every other wrong type is malformed.
  @ParameterizedTest
  @ValueSource(strings = {"false", "0", "\"\"", "0.0", "true", "5", "\"x\"", "{}"})
  void falsyOrWrongTypedListsAreMalformed(String value) {
    for (final String field : new String[] {"mx_records", "ips"}) {
      for (final RealtimeMode mode : RealtimeMode.values()) {
        server.enqueue(Reply.json(200, "{\"" + field + "\":" + value + "}"));
        assertThatThrownBy(() -> client.realtime().validate(EMAIL, mode))
            .isExactlyInstanceOf(ApiException.class);
      }
    }
  }
}
