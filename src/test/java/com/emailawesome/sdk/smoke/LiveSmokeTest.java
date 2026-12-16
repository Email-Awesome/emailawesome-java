package com.emailawesome.sdk.smoke;

import static org.assertj.core.api.Assertions.assertThat;

import com.emailawesome.sdk.EmailAwesomeClient;
import com.emailawesome.sdk.model.AccountStatus;
import com.emailawesome.sdk.model.Callback;
import com.emailawesome.sdk.model.CreateValidationRequest;
import com.emailawesome.sdk.model.ListExport;
import com.emailawesome.sdk.model.RealtimeMode;
import com.emailawesome.sdk.model.RealtimeResult;
import com.emailawesome.sdk.model.UploadListRequest;
import com.emailawesome.sdk.model.Validation;
import com.emailawesome.sdk.model.ValidationList;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Live smoke suite. Runs only under {@code mvn -Psmoke verify}; the default build
 * excludes the {@code smoke} tag. Needs {@code EMAIL_AWESOME_API_KEY} and {@code
 * EMAIL_AWESOME_BASE_URL}; fails fast when either is missing. Uses synthetic addresses only and
 * never waits for a validation to complete.
 */
@Tag("smoke")
class LiveSmokeTest {

  private static EmailAwesomeClient client;

  @BeforeAll
  static void connect() {
    SmokeEnv.check(System.getenv());
    final String key = System.getenv("EMAIL_AWESOME_API_KEY");
    final String baseUrl = System.getenv("EMAIL_AWESOME_BASE_URL");
    client =
        EmailAwesomeClient.builder()
            .apiKey(key)
            .baseUrl(baseUrl)
            .timeout(Duration.ofSeconds(60))
            .build();
  }

  @AfterAll
  static void close() {
    if (client != null) {
      client.close();
    }
  }

  @Test
  void accountStatusReturnsBalance() {
    final AccountStatus status = client.account().status();
    // The balance may be null for an account without one; the call itself must succeed.
    assertThat(status).isNotNull();
  }

  @Test
  void realtimeReturnsStatus() {
    final RealtimeResult result =
        client.realtime().validate("smoke-realtime@example.com", RealtimeMode.STANDARD);
    assertThat(result.getStatus()).isNotBlank();
  }

  @Test
  void asyncCreateReturnsId() {
    final Validation validation =
        client
            .validations()
            .create(
                CreateValidationRequest.builder()
                    .email("smoke-async@example.com")
                    .callback(Callback.builder().url("https://example.com/callback").build())
                    .build());
    assertThat(validation.getId()).isNotEmpty();
  }

  @Test
  void uploadAndExportLink() {
    final String csv =
        "email\nsmoke-1-"
            + UUID.randomUUID()
            + "@example.com\nsmoke-2-"
            + UUID.randomUUID()
            + "@example.com\nsmoke-3-"
            + UUID.randomUUID()
            + "@example.com\n";
    final ValidationList list =
        client
            .lists()
            .upload(
                UploadListRequest.builder()
                    .file(csv.getBytes(StandardCharsets.UTF_8), "smoke.csv")
                    .build());
    assertThat(list.getId()).isNotEmpty();

    final ListExport export = client.lists().exportLink(list.getId(), null);
    assertThat(export.getDownloadLink()).isNotBlank();
  }
}
