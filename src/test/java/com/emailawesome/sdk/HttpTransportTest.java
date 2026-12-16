package com.emailawesome.sdk;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.emailawesome.sdk.StubServer.Reply;
import com.emailawesome.sdk.errors.ConnectionException;
import com.emailawesome.sdk.errors.TimeoutException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;

/**
 * Transport tests.
 *
 * <p>PACKAGE-PRIVATE API REQUIRED FROM THE TRANSPORT (all in package {@code com.emailawesome.sdk}; resource
 * classes will be built on top of it, so no resource methods are needed yet):
 *
 * <pre>
 * EmailAwesomeClient.builder()                      // public
 *     .apiKey(String)  .baseUrl(String)  .timeout(Duration)  .maxRetries(int)   // public
 *     .env(java.util.function.Function&lt;String,String&gt;)  // package-private: env lookup, default System::getenv
 *     .sleeper(java.util.function.LongConsumer)          // package-private: backoff sleep in millis,
 *                                                        //   default Thread.sleep
 *     .jitter(java.util.function.DoubleSupplier)         // package-private: value in [0,1) multiplied into
 *                                                        //   the backoff ceiling (full jitter); default Math.random
 *     .build()                                           // throws ConfigurationException
 *
 * EmailAwesomeClient implements AutoCloseable (close() is idempotent, no checked exception) and has
 *     String baseUrl(); Duration timeout(); int maxRetries();        // package-private accessors
 *     RawResponse send(String method, String path, String jsonBody, boolean safe)   // package-private
 *         path includes any query string; jsonBody may be null; safe=true means retryable
 *         (GET and export-link creation), false means never retried (create*, upload, realtime).
 *         Sends x-api-key, User-Agent, Accept: application/json and, with a body,
 *         Content-Type: application/json. Returns 2xx as RawResponse, otherwise throws an
 *         EmailAwesomeException subclass. After close(), throws IllegalStateException.
 *
 * EmailAwesomeClient.RawResponse (package-private nested class): int status(); String body();
 *     String header(String nameCaseInsensitive)  // null when absent
 *
 * com.emailawesome.sdk.errors.ConnectionException / TimeoutException: boolean outcomeUnknown() is true
 *     when the request was unsafe (send may have taken effect), false for safe requests.
 *
 * RULES (V.5, PII), apply to every exception the transport throws:
 *   1. 409 by status alone: any 409 maps to DuplicateListUploadException whatever the body
 *      (earlier-list fields non-null only when errors[0] carries id, name and creation_date).
 *   2. Redaction: getMessage(), toString() and every getCause() in the chain of ApiException,
 *      TimeoutException and ConnectionException never contain the API key or the request email
 *      (request URL, body or server echo). Server messages are kept, with the key replaced by
 *      "[REDACTED]" and email addresses by "[EMAIL]".
 * </pre>
 */
class HttpTransportTest {

  private static EmailAwesomeClient.Builder builder(StubServer stub) {
    return EmailAwesomeClient.builder()
        .env(name -> null)
        .apiKey("test-key-abc")
        .baseUrl(stub.baseUrl())
        .sleeper(millis -> {})
        .jitter(() -> 1.0);
  }

  @Test
  void everyRequestCarriesApiKeyAndUserAgent() {
    try (StubServer stub = new StubServer();
        EmailAwesomeClient client = builder(stub).build()) {
      client.send("GET", "/api/billing/me", null, true);
      client.send("POST", "/api/validations/email_validation", "{\"email\":\"a@b.co\"}", false);
      client.send("GET", "/api/validations/lists/1", null, true);

      final String expectedUa =
          "emailawesome-java/[0-9][^ ]* \\(java/" + java.util.regex.Pattern.quote(System.getProperty("java.version")) + "\\)";
      assertThat(stub.requests()).hasSize(3);
      for (final StubServer.Captured r : stub.requests()) {
        assertThat(r.headers.get("x-api-key")).isEqualTo("test-key-abc");
        assertThat(r.headers.get("user-agent")).matches(expectedUa);
        assertThat(r.headers.get("accept")).contains("application/json");
      }
    }
  }

  @Test
  void postSendsJsonBodyUnchangedWithContentType() {
    try (StubServer stub = new StubServer();
        EmailAwesomeClient client = builder(stub).build()) {
      stub.enqueue(Reply.json(201, "{\"id\":\"v1\"}"));
      final EmailAwesomeClient.RawResponse res =
          client.send("POST", "/api/validations/email_validation", "{\"email\":\"a@b.co\"}", false);
      assertThat(res.status()).isEqualTo(201);
      assertThat(res.body()).isEqualTo("{\"id\":\"v1\"}");
      final StubServer.Captured r = stub.requests().get(0);
      assertThat(r.method).isEqualTo("POST");
      assertThat(r.path).isEqualTo("/api/validations/email_validation");
      assertThat(r.body).isEqualTo("{\"email\":\"a@b.co\"}");
      assertThat(r.headers.get("content-type")).startsWith("application/json");
    }
  }

  @Test
  void queryStringIsPassedThrough() {
    try (StubServer stub = new StubServer();
        EmailAwesomeClient client = builder(stub).build()) {
      client.send("GET", "/api/validations/lists/1?include_emails=false", null, true);
      assertThat(stub.requests().get(0).path).isEqualTo("/api/validations/lists/1?include_emails=false");
    }
  }

  @Test
  void clientIsAutoCloseableAndRejectsUseAfterClose() {
    try (StubServer stub = new StubServer()) {
      final EmailAwesomeClient client = builder(stub).build();
      client.close();
      client.close(); // idempotent
      assertThatThrownBy(() -> client.send("GET", "/api/billing/me", null, true))
          .isInstanceOf(IllegalStateException.class);
      assertThat(stub.requestCount()).isZero();
    }
  }

  @Test
  void clientIsSafeForConcurrentUse() throws Exception {
    final int threads = 16;
    final int perThread = 10;
    try (StubServer stub = new StubServer();
        EmailAwesomeClient client = builder(stub).build()) {
      stub.fallback(Reply.json(200, "{\"balance\":1}"));
      final ExecutorService pool = Executors.newFixedThreadPool(threads);
      try {
        final List<Callable<Integer>> jobs = new ArrayList<>();
        for (int t = 0; t < threads; t++) {
          jobs.add(
              () -> {
                int ok = 0;
                for (int i = 0; i < perThread; i++) {
                  if (client.send("GET", "/api/billing/me", null, true).status() == 200) {
                    ok++;
                  }
                }
                return ok;
              });
        }
        int total = 0;
        for (final Future<Integer> f : pool.invokeAll(jobs)) {
          total += f.get();
        }
        assertThat(total).isEqualTo(threads * perThread);
        assertThat(stub.requestCount()).isEqualTo(threads * perThread);
      } finally {
        pool.shutdownNow();
      }
    }
  }

  @Test
  void unsafeRequestIoFailureIsNotRetriedAndFlaggedOutcomeUnknown() {
    try (StubServer stub = new StubServer();
        EmailAwesomeClient client = builder(stub).build()) {
      stub.enqueue(Reply.dropConnection());
      assertThatThrownBy(
              () -> client.send("POST", "/api/validations/email_validation", "{}", false))
          .isInstanceOfSatisfying(
              ConnectionException.class, e -> assertThat(e.outcomeUnknown()).isTrue());
      assertThat(stub.requestCount()).isEqualTo(1);
    }
  }

  @Test
  void safeRequestIoFailureIsRetriedAndNotFlaggedOutcomeUnknown() {
    try (StubServer stub = new StubServer();
        EmailAwesomeClient client = builder(stub).maxRetries(1).build()) {
      stub.enqueue(Reply.dropConnection(), Reply.dropConnection());
      assertThatThrownBy(() -> client.send("GET", "/api/billing/me", null, true))
          .isInstanceOfSatisfying(
              ConnectionException.class, e -> assertThat(e.outcomeUnknown()).isFalse());
      assertThat(stub.requestCount()).isEqualTo(2);
    }
  }

  @Test
  void connectionRefusedIsAConnectionException() {
    final String deadUrl;
    try (StubServer stub = new StubServer()) {
      deadUrl = stub.baseUrl();
    }
    try (EmailAwesomeClient client =
        EmailAwesomeClient.builder()
            .env(name -> null)
            .apiKey("test-key-abc")
            .baseUrl(deadUrl)
            .maxRetries(0)
            .build()) {
      assertThatThrownBy(() -> client.send("POST", "/x", "{}", false))
          .isInstanceOfSatisfying(
              ConnectionException.class,
              e -> {
                assertThat(e.outcomeUnknown()).isTrue();
                assertThat(String.valueOf(e.getMessage())).doesNotContain("test-key-abc");
              });
    }
  }

  @Test
  void clientTimeoutOnUnsafeRequestIsATimeoutExceptionWithOutcomeUnknown() {
    try (StubServer stub = new StubServer();
        EmailAwesomeClient client = builder(stub).timeout(Duration.ofMillis(200)).build()) {
      stub.enqueue(Reply.json(200, "{}").delay(1500));
      assertThatThrownBy(
              () -> client.send("POST", "/api/validations/email_validation", "{}", false))
          .isInstanceOfSatisfying(
              TimeoutException.class, e -> assertThat(e.outcomeUnknown()).isTrue());
      assertThat(stub.requestCount()).isEqualTo(1);
    }
  }

  @Test
  void apiKeyNeverAppearsInExceptionsEvenWhenTheServerEchoesIt() {
    try (StubServer stub = new StubServer();
        EmailAwesomeClient client = builder(stub).build()) {
      stub.enqueue(
          Reply.text(400, "bad request for key test-key-abc"),
          Reply.json(403, "{\"message\":\"Forbidden test-key-abc\"}"),
          Reply.json(
              400,
              "{\"size\":1,\"uuid\":\"u\",\"errors\":[{\"code\":\"c\",\"message\":\"m test-key-abc\",\"trace\":\"t\"}]}"));
      for (int i = 0; i < 3; i++) {
        assertThatThrownBy(() -> client.send("GET", "/x", null, true))
            .satisfies(
                e -> {
                  assertThat(String.valueOf(e.getMessage())).doesNotContain("test-key-abc");
                  assertThat(e.toString()).doesNotContain("test-key-abc");
                });
      }
    }
  }

  private static void assertNoSecretsInChain(Throwable t) {
    Throwable cur = t;
    int depth = 0;
    while (cur != null && depth++ < 20) {
      assertThat(String.valueOf(cur.getMessage()))
          .doesNotContain("test-key-abc")
          .doesNotContain("jane.doe@example.com");
      assertThat(cur.toString())
          .doesNotContain("test-key-abc")
          .doesNotContain("jane.doe@example.com");
      cur = cur.getCause();
    }
  }

  @Test
  void timeoutExceptionNeverLeaksKeyOrRequestEmailInMessageToStringOrCauses() {
    try (StubServer stub = new StubServer();
        EmailAwesomeClient client = builder(stub).timeout(Duration.ofMillis(200)).build()) {
      stub.enqueue(Reply.json(200, "{}").delay(1500));
      assertThatThrownBy(
              () ->
                  client.send(
                      "POST",
                      "/api/validations/email_validation?email=jane.doe@example.com",
                      "{\"email\":\"jane.doe@example.com\"}",
                      false))
          .isInstanceOf(TimeoutException.class)
          .satisfies(HttpTransportTest::assertNoSecretsInChain);
    }
  }

  @Test
  void connectionExceptionFromDroppedConnectionNeverLeaksKeyOrRequestEmail() {
    try (StubServer stub = new StubServer();
        EmailAwesomeClient client = builder(stub).build()) {
      stub.enqueue(Reply.dropConnection());
      assertThatThrownBy(
              () ->
                  client.send(
                      "POST",
                      "/api/validations/email_validation?email=jane.doe@example.com",
                      "{\"email\":\"jane.doe@example.com\"}",
                      false))
          .isInstanceOf(ConnectionException.class)
          .satisfies(HttpTransportTest::assertNoSecretsInChain);
    }
  }

  @Test
  void connectionExceptionFromRefusedConnectionNeverLeaksKeyOrRequestEmail() {
    final String deadUrl;
    try (StubServer stub = new StubServer()) {
      deadUrl = stub.baseUrl();
    }
    try (EmailAwesomeClient client =
        EmailAwesomeClient.builder()
            .env(name -> null)
            .apiKey("test-key-abc")
            .baseUrl(deadUrl)
            .maxRetries(0)
            .build()) {
      assertThatThrownBy(
              () ->
                  client.send(
                      "POST", "/x?email=jane.doe@example.com", "{\"email\":\"jane.doe@example.com\"}", false))
          .isInstanceOf(ConnectionException.class)
          .satisfies(HttpTransportTest::assertNoSecretsInChain);
    }
  }

  @Test
  void apiExceptionCauseChainNeverLeaksKeyOrEmailWhenServerEchoesThem() {
    try (StubServer stub = new StubServer();
        EmailAwesomeClient client = builder(stub).build()) {
      stub.enqueue(
          Reply.text(400, "bad jane.doe@example.com key test-key-abc"),
          Reply.json(
              400,
              "{\"size\":1,\"uuid\":\"u\",\"errors\":[{\"code\":\"c\",\"message\":\"jane.doe@example.com test-key-abc\",\"trace\":\"t\"}]}"));
      for (int i = 0; i < 2; i++) {
        assertThatThrownBy(() -> client.send("GET", "/x", null, true))
            .satisfies(HttpTransportTest::assertNoSecretsInChain);
      }
    }
  }

  @Test
  void successfulCallsAreSerialisedIndependentlyOfEachOther() {
    try (StubServer stub = new StubServer();
        EmailAwesomeClient client = builder(stub).build()) {
      stub.enqueue(Reply.json(200, "{\"n\":1}"), Reply.json(200, "{\"n\":2}"));
      final List<String> bodies = new ArrayList<>();
      bodies.add(client.send("GET", "/a", null, true).body());
      bodies.add(client.send("GET", "/b", null, true).body());
      assertThat(bodies).containsExactly("{\"n\":1}", "{\"n\":2}");
      assertThat(Collections.unmodifiableList(stub.requests())).extracting(r -> r.path).containsExactly("/a", "/b");
    }
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.CsvSource({
    "301,GET", "302,GET", "307,GET", "308,GET", "301,POST", "302,POST", "307,POST", "308,POST"
  })
  void redirectsAreNeverFollowedAndNothingReachesTheTarget(int status, String method) {
    try (StubServer target = new StubServer();
        StubServer origin = new StubServer();
        EmailAwesomeClient client =
            EmailAwesomeClient.builder()
                .env(n -> null)
                .apiKey("secret-key")
                .baseUrl(origin.baseUrl())
                .sleeper(millis -> {})
                .jitter(() -> 0.0)
                .build()) {
      origin.fallback(
          Reply.text(status, "moved").header("Location", target.baseUrl() + "/stolen"));
      final boolean safe = "GET".equals(method);
      assertThatThrownBy(
              () -> client.send(method, "/api/x", safe ? null : "{\"a\":1}", safe))
          .isInstanceOf(com.emailawesome.sdk.errors.ApiException.class)
          .satisfies(
              e ->
                  assertThat(((com.emailawesome.sdk.errors.ApiException) e).httpStatus())
                      .isEqualTo(status));
      assertThat(target.requestCount()).isZero();
    }
  }
}
