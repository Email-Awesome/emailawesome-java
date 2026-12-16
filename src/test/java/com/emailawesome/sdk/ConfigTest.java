package com.emailawesome.sdk;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.emailawesome.sdk.errors.ConfigurationException;
import com.emailawesome.sdk.errors.EmailAwesomeException;
import java.time.Duration;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ConfigTest {

  private static EmailAwesomeClient.Builder withEnv(Map<String, String> env) {
    return EmailAwesomeClient.builder().env(env::get);
  }

  @Test
  void missingKeyAndNoEnvironmentVariableFailsBeforeAnyRequest() {
    try (StubServer stub = new StubServer()) {
      assertThatThrownBy(() -> withEnv(Collections.emptyMap()).baseUrl(stub.baseUrl()).build())
          .isInstanceOf(ConfigurationException.class)
          .isInstanceOf(EmailAwesomeException.class)
          .hasMessageContaining("EMAIL_AWESOME_API_KEY");
      assertThat(stub.requestCount()).isZero();
    }
  }

  @Test
  void blankKeyIsRejected() {
    assertThatThrownBy(() -> withEnv(Collections.emptyMap()).apiKey("  ").build())
        .isInstanceOf(ConfigurationException.class);
  }

  @Test
  void environmentVariableIsTheFallbackKey() {
    final Map<String, String> env = new HashMap<>();
    env.put("EMAIL_AWESOME_API_KEY", "env-key-123");
    try (StubServer stub = new StubServer();
        EmailAwesomeClient client = withEnv(env).baseUrl(stub.baseUrl()).build()) {
      client.send("GET", "/api/billing/me", null, true);
      assertThat(stub.requests().get(0).headers.get("x-api-key")).isEqualTo("env-key-123");
    }
  }

  @Test
  void explicitKeyWinsOverEnvironment() {
    final Map<String, String> env = new HashMap<>();
    env.put("EMAIL_AWESOME_API_KEY", "env-key-123");
    try (StubServer stub = new StubServer();
        EmailAwesomeClient client =
            withEnv(env).apiKey("explicit-key").baseUrl(stub.baseUrl()).build()) {
      client.send("GET", "/api/billing/me", null, true);
      assertThat(stub.requests().get(0).headers.get("x-api-key")).isEqualTo("explicit-key");
    }
  }

  @Test
  void defaultsAreProductionBaseUrlThirtySecondTimeoutAndThreeRetries() {
    try (EmailAwesomeClient client =
        withEnv(Collections.emptyMap()).apiKey("k").build()) {
      assertThat(client.baseUrl()).isEqualTo("https://api.emailawesome.com");
      assertThat(client.timeout()).isEqualTo(Duration.ofSeconds(30));
      assertThat(client.maxRetries()).isEqualTo(3);
    }
  }

  @Test
  void baseUrlOverrideIsHonouredAndTrailingSlashIgnored() {
    try (EmailAwesomeClient client =
        withEnv(Collections.emptyMap())
            .apiKey("k")
            .baseUrl("https://api.example.test/")
            .build()) {
      assertThat(client.baseUrl()).isEqualTo("https://api.example.test");
    }
  }

  @Test
  void overridesForTimeoutAndMaxRetries() {
    try (EmailAwesomeClient client =
        withEnv(Collections.emptyMap())
            .apiKey("k")
            .timeout(Duration.ofSeconds(5))
            .maxRetries(1)
            .build()) {
      assertThat(client.timeout()).isEqualTo(Duration.ofSeconds(5));
      assertThat(client.maxRetries()).isEqualTo(1);
    }
  }

  @Test
  void invalidBaseUrlIsAConfigurationExceptionAndDoesNotLeakTheKey() {
    assertThatThrownBy(
            () -> withEnv(Collections.emptyMap()).apiKey("super-secret-key").baseUrl("not a url").build())
        .isInstanceOf(ConfigurationException.class)
        .satisfies(e -> assertThat(e.getMessage()).doesNotContain("super-secret-key"));
  }

  @Test
  void negativeMaxRetriesAndNonPositiveTimeoutAreRejected() {
    assertThatThrownBy(() -> withEnv(Collections.emptyMap()).apiKey("k").maxRetries(-1).build())
        .isInstanceOf(ConfigurationException.class);
    assertThatThrownBy(
            () -> withEnv(Collections.emptyMap()).apiKey("k").timeout(Duration.ZERO).build())
        .isInstanceOf(ConfigurationException.class);
  }

  @Test
  void clientToStringNeverContainsTheKey() {
    try (EmailAwesomeClient client =
        withEnv(Collections.emptyMap()).apiKey("super-secret-key").build()) {
      assertThat(client.toString()).doesNotContain("super-secret-key");
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {"bad\nkey", "bad\r\nkey", "bad\u0000key", "bad\u007fkey", "kéy", "tab\tkey", "   ", "inner space"})
  void keysWithControlCharsNonAsciiBlankOrInnerWhitespaceAreRejectedWithoutLeaking(String key) {
    try (StubServer stub = new StubServer()) {
      assertThatThrownBy(
              () -> withEnv(Collections.emptyMap()).apiKey(key).baseUrl(stub.baseUrl()).build())
          .isInstanceOf(ConfigurationException.class)
          .satisfies(
              e -> {
                if (!key.trim().isEmpty()) {
                  assertThat(e.getMessage()).doesNotContain(key.trim());
                  assertThat(e.toString()).doesNotContain(key.trim());
                }
              });
      assertThat(stub.requestCount()).isZero();
    }
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "http://api.example.com",
        "http://localhost.evil.com",
        "http://127.0.0.1.evil.com",
        "http://localhost@evil.com"
      })
  void plainHttpToNonLoopbackHostsIsRejected(String url) {
    assertThatThrownBy(() -> withEnv(Collections.emptyMap()).apiKey("k").baseUrl(url).build())
        .isInstanceOf(ConfigurationException.class);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "http://localhost:4010",
        "http://127.0.0.1:4010",
        "http://[::1]:4010",
        "https://api.example.com"
      })
  void loopbackHttpAndHttpsAreAccepted(String url) {
    try (EmailAwesomeClient client =
        withEnv(Collections.emptyMap()).apiKey("k").baseUrl(url).build()) {
      assertThat(client.baseUrl()).isEqualTo(url);
    }
  }
}
