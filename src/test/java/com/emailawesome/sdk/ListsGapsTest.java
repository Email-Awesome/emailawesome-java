package com.emailawesome.sdk;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.emailawesome.sdk.StubServer.Reply;
import com.emailawesome.sdk.errors.ApiException;
import com.emailawesome.sdk.errors.ConfigurationException;
import com.emailawesome.sdk.errors.TimeoutException;
import com.emailawesome.sdk.model.UploadListRequest;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Lists behaviour test gaps. */
class ListsGapsTest {

  private StubServer api;
  private StubServer linkHost;
  private EmailAwesomeClient client;

  @TempDir Path dir;

  @BeforeEach
  void setUp() {
    api = new StubServer();
    linkHost = new StubServer();
    client =
        EmailAwesomeClient.builder()
            .apiKey("ea_test_key_123")
            .baseUrl(api.baseUrl())
            .timeout(Duration.ofMillis(300))
            .maxRetries(0)
            .sleeper(d -> {})
            .jitter(() -> 0)
            .build();
  }

  @AfterEach
  void tearDown() {
    client.close();
    api.close();
    linkHost.close();
  }

  private static String exportWire(String link) {
    return "{\"id\":\"e-1\",\"download_link\":\"" + link + "\"}";
  }

  // --- timeouts ---

  @Test
  void anExportLinkTimeoutIsATimeoutExceptionWithOutcomeKnown() {
    api.fallback(Reply.json(201, exportWire("https://files.example.com/x")).delay(1500));
    assertThatThrownBy(() -> client.lists().exportLink("l-1", null))
        .isInstanceOfSatisfying(
            TimeoutException.class, e -> assertThat(e.outcomeUnknown()).isFalse());
    assertThat(api.requestCount()).isEqualTo(1);
  }

  @Test
  void aDownloadTimeoutOnTheExportStepLeavesNoFile() throws Exception {
    api.fallback(Reply.json(201, exportWire(linkHost.baseUrl() + "/f")).delay(1500));
    final Path dest = dir.resolve("out.csv");
    assertThatThrownBy(() -> client.lists().download("l-1", dest, null))
        .isInstanceOf(TimeoutException.class);
    assertThat(dest).doesNotExist();
    try (Stream<Path> s = Files.list(dir)) {
      assertThat(s).isEmpty();
    }
    assertThat(linkHost.requestCount()).isZero();
  }

  @Test
  void aDownloadTimeoutWaitingForTheLinkHostLeavesNoFileAndWritesNothingToAStream()
      throws Exception {
    api.fallback(Reply.json(201, exportWire(linkHost.baseUrl() + "/f")));
    linkHost.fallback(Reply.text(200, "a,b\n").delay(1500));
    final Path dest = dir.resolve("out.csv");
    assertThatThrownBy(() -> client.lists().download("l-1", dest, null))
        .isInstanceOfSatisfying(
            TimeoutException.class, e -> assertThat(e.outcomeUnknown()).isFalse());
    assertThat(dest).doesNotExist();
    final ByteArrayOutputStream sink = new ByteArrayOutputStream();
    assertThatThrownBy(() -> client.lists().download("l-1", sink, null))
        .isInstanceOf(TimeoutException.class);
    assertThat(sink.size()).isZero();
  }

  // --- base URL with an empty query or fragment ---

  @ParameterizedTest
  @ValueSource(
      strings = {
        "https://api.example.com?",
        "https://api.example.com#",
        "https://api.example.com/?",
        "https://api.example.com/#",
        "https://api.example.com/v1?#",
        "http://localhost:4010?",
        "http://localhost:4010#"
      })
  void anEmptyQueryOrFragmentOnTheBaseUrlIsRejected(String url) {
    assertThatThrownBy(
            () ->
                EmailAwesomeClient.builder()
                    .env(n -> null)
                    .apiKey("ea_test_key_123")
                    .baseUrl(url)
                    .build())
        .isInstanceOf(ConfigurationException.class);
  }

  // --- counts are type-checked, not intValue-truncated ---

  private static Stream<Arguments> badCounts() {
    return Stream.of("2.5", "\"5\"", "true", "3000000000", "1e10", "[]", "{}", "-3000000000")
        .flatMap(
            v ->
                Stream.of(
                    Arguments.of("total_emails", v),
                    Arguments.of("email_metrics.valid_emails", v),
                    Arguments.of("email_metrics.invalid_emails", v),
                    Arguments.of("email_metrics.unknown_emails", v),
                    Arguments.of("email_metrics.catch_all_emails", v),
                    Arguments.of("email_metrics.pending_emails", v),
                    Arguments.of("validation_email_metrics.pending", v),
                    Arguments.of("validation_email_metrics.completed", v),
                    Arguments.of("validation_email_metrics.failed", v),
                    Arguments.of("validation_email_metrics.in_progress", v),
                    Arguments.of("validation_email_metrics.total", v)));
  }

  private static String body(String path, String value) {
    final int dot = path.indexOf('.');
    if (dot < 0) {
      return "{\"id\":\"l-1\",\"status\":\"PENDING\",\"" + path + "\":" + value + "}";
    }
    return "{\"id\":\"l-1\",\"status\":\"PENDING\",\""
        + path.substring(0, dot)
        + "\":{\""
        + path.substring(dot + 1)
        + "\":"
        + value
        + "}}";
  }

  @ParameterizedTest(name = "{0} = {1}")
  @MethodSource("badCounts")
  void aWrongTypedOrOutOfRangeCountIsMalformedOnGet(String path, String value) {
    api.enqueue(Reply.json(200, body(path, value)));
    assertThatThrownBy(() -> client.lists().get("l-1"))
        .isExactlyInstanceOf(ApiException.class)
        .hasNoCause();
  }

  @ParameterizedTest(name = "{0} = {1}")
  @MethodSource("badCounts")
  void aWrongTypedOrOutOfRangeTotalEmailsIsMalformedOnUpload(String path, String value) {
    if (!path.equals("total_emails")) {
      return;
    }
    api.enqueue(Reply.json(201, body(path, value)));
    assertThatThrownBy(
            () ->
                client
                    .lists()
                    .upload(
                        UploadListRequest.builder()
                            .file("a@example.com\n".getBytes(StandardCharsets.UTF_8), "e.csv")
                            .build()))
        .isExactlyInstanceOf(ApiException.class);
  }

  @Test
  void integralFloatCountsAreAcceptedByValue() {
    api.enqueue(
        Reply.json(
            200,
            "{\"id\":\"l-1\",\"status\":\"PENDING\",\"email_metrics\":{\"valid_emails\":10.0,"
                + "\"invalid_emails\":1e1},\"validation_email_metrics\":{\"total\":3.0}}"));
    assertThatCode(
            () -> {
              final com.emailawesome.sdk.model.ValidationListDetails d =
                  client.lists().get("l-1");
              assertThat(d.getEmailMetrics().getValidEmails()).isEqualTo(10);
              assertThat(d.getEmailMetrics().getInvalidEmails()).isEqualTo(10);
              assertThat(d.getValidationEmailMetrics().getTotal()).isEqualTo(3);
            })
        .doesNotThrowAnyException();
  }
}
