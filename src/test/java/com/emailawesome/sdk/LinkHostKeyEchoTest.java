package com.emailawesome.sdk;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.emailawesome.sdk.errors.ApiException;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * A non-2xx answer from the link host that echoes the client's API key (as is, or in its
 * URL-encoded form) never shows the key in the exception message, the messages, the raw body or
 * toString.
 */
class LinkHostKeyEchoTest {

  private static final String KEY = "ea_live/key+with=specials&more987";

  private StubServer api;
  private ServerSocket raw;
  private Thread rawThread;
  private EmailAwesomeClient client;

  @BeforeEach
  void setUp() {
    api = new StubServer();
    client =
        EmailAwesomeClient.builder()
            .apiKey(KEY)
            .baseUrl(api.baseUrl())
            .timeout(Duration.ofSeconds(5))
            .maxRetries(0)
            .sleeper(d -> {})
            .jitter(() -> 0)
            .build();
  }

  @AfterEach
  void tearDown() throws IOException {
    client.close();
    api.close();
    if (raw != null) {
      raw.close();
    }
  }

  private void serve(String contentType, String body) throws IOException {
    serve(403, contentType, body);
  }

  private void serve(int status, String contentType, String body) throws IOException {
    raw = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
    final byte[] payload = body.getBytes(StandardCharsets.UTF_8);
    rawThread =
        new Thread(
            () -> {
              try (Socket s = raw.accept()) {
                final InputStream in = s.getInputStream();
                int matched = 0;
                while (matched < 4) {
                  final int b = in.read();
                  if (b < 0) {
                    return;
                  }
                  matched = b == "\r\n\r\n".charAt(matched) ? matched + 1 : (b == '\r' ? 1 : 0);
                }
                final ByteArrayOutputStream out = new ByteArrayOutputStream();
                final byte[] head =
                    ("HTTP/1.1 " + status + " X\r\nContent-Type: "
                            + contentType
                            + "\r\nContent-Length: "
                            + payload.length
                            + "\r\n\r\n")
                        .getBytes(StandardCharsets.US_ASCII);
                out.write(head, 0, head.length);
                out.write(payload, 0, payload.length);
                s.getOutputStream().write(out.toByteArray());
                s.getOutputStream().flush();
              } catch (IOException ignored) {
                // closing the socket is the scenario
              }
            });
    rawThread.setDaemon(true);
    rawThread.start();
    api.fallback(
        StubServer.Reply.json(
            201,
            "{\"id\":\"e-1\",\"download_link\":\"http://127.0.0.1:"
                + raw.getLocalPort()
                + "/f?token=SIGNEDTOKEN\"}"));
  }

  @ParameterizedTest(name = "{0} body echoing the key {1}")
  @CsvSource({
    "text/plain,raw",
    "text/plain,encoded",
    "application/json,raw",
    "application/json,encoded"
  })
  void aLinkHostErrorBodyNeverShowsTheKey(String type, String form) throws IOException {
    final String echoed =
        "raw".equals(form) ? KEY : URLEncoder.encode(KEY, StandardCharsets.UTF_8);
    final String body =
        type.equals("text/plain")
            ? "denied for Bearer " + echoed + " by policy"
            : "{\"error\":{\"code\":\"denied\",\"message\":\"bad key " + echoed + " given\"}}";
    serve(type, body);
    assertThatThrownBy(() -> client.lists().download("l-1", new ByteArrayOutputStream(), null))
        .isInstanceOf(ApiException.class)
        .satisfies(
            t -> {
              final ApiException e = (ApiException) t;
              final String all =
                  e.getMessage()
                      + "|"
                      + e
                      + "|"
                      + e.rawBody()
                      + "|"
                      + String.join("|", e.messages());
              assertThat(e.httpStatus()).isEqualTo(403);
              assertThat(all).doesNotContain(KEY);
              assertThat(all).doesNotContain(URLEncoder.encode(KEY, StandardCharsets.UTF_8));
              assertThat(all).doesNotContain("987");
              assertThat(e.rawBody()).contains("[REDACTED]");
            });
  }

  @Test
  void aServerErrorBodyEchoingTheKeyIsRedactedInTheMessage() throws IOException {
    serve(500, "text/plain", "upstream failed for Bearer " + KEY + " twice");
    assertThatThrownBy(() -> client.lists().download("l-1", new ByteArrayOutputStream(), null))
        .isInstanceOf(ApiException.class)
        .satisfies(
            t -> {
              final ApiException e = (ApiException) t;
              assertThat(e.httpStatus()).isEqualTo(500);
              assertThat(e.getMessage()).contains("[REDACTED]");
              assertThat(e.getMessage()).doesNotContain(KEY, "987");
              assertThat(e.toString()).doesNotContain(KEY, "987");
              assertThat(e.rawBody()).contains("[REDACTED]").doesNotContain("987");
            });
  }
}
