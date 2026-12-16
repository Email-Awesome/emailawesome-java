package com.emailawesome.sdk;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.emailawesome.sdk.StubServer.Reply;
import com.emailawesome.sdk.errors.ApiException;
import com.emailawesome.sdk.errors.AuthenticationException;
import com.emailawesome.sdk.errors.ConnectionException;
import com.emailawesome.sdk.errors.ServerException;
import com.emailawesome.sdk.errors.TimeoutException;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.Deflater;
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Parity rule: when the link host answers non-2xx and reading its
 * best-effort 64 KiB error body fails (reset mid-body, failed read past the cap, stalled body), the
 * SDK raises the status-mapped exception for the real status carrying the text read so far,
 * trimmed of its final partial token, never a ConnectionException or TimeoutException.
 * Compressed error bodies: the Java client sends no Accept-Encoding and never decodes, so a
 * compressed body is opaque bytes that cannot leak a prefix of a link secret.
 */
class LinkHostErrorBodyTest {

  private static final String SECRET = "SIGNEDSECRETTOKEN987";
  private static final int CAP = 64 * 1024;

  private StubServer api;
  private ServerSocket raw;
  private Thread rawThread;
  private final CountDownLatch release = new CountDownLatch(1);
  private final List<String> requestHeads = Collections.synchronizedList(new ArrayList<>());
  private EmailAwesomeClient client;

  @BeforeEach
  void setUp() {
    api = new StubServer();
    client =
        EmailAwesomeClient.builder()
            .apiKey("ea_test_key_123")
            .baseUrl(api.baseUrl())
            .timeout(Duration.ofMillis(600))
            .maxRetries(0)
            .sleeper(d -> {})
            .jitter(() -> 0)
            .build();
  }

  @AfterEach
  void tearDown() throws IOException {
    release.countDown();
    client.close();
    api.close();
    if (raw != null) {
      raw.close();
    }
    if (rawThread != null) {
      rawThread.interrupt();
    }
  }

  /** One raw HTTP response: head then body bytes, then closes (or stalls first). */
  private void serve(byte[] response, boolean stall) throws IOException {
    raw = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
    rawThread =
        new Thread(
            () -> {
              try (Socket s = raw.accept()) {
                final InputStream in = s.getInputStream();
                final StringBuilder head = new StringBuilder();
                int matched = 0;
                while (matched < 4) {
                  final int b = in.read();
                  if (b < 0) {
                    return;
                  }
                  head.append((char) b);
                  matched = b == "\r\n\r\n".charAt(matched) ? matched + 1 : (b == '\r' ? 1 : 0);
                }
                requestHeads.add(head.toString());
                final OutputStream out = s.getOutputStream();
                out.write(response);
                out.flush();
                if (stall) {
                  release.await(10, TimeUnit.SECONDS);
                }
              } catch (IOException | InterruptedException ignored) {
                // closing the socket is the scenario
              }
            });
    rawThread.setDaemon(true);
    rawThread.start();
    api.fallback(
        Reply.json(
            201,
            "{\"id\":\"e-1\",\"download_link\":\"http://127.0.0.1:"
                + raw.getLocalPort()
                + "/f?token="
                + SECRET
                + "\"}"));
  }

  private static byte[] response(int status, String extraHeaders, long length, byte[] body) {
    final ByteArrayOutputStream out = new ByteArrayOutputStream();
    final byte[] head =
        ("HTTP/1.1 " + status + " X\r\n" + extraHeaders + "Content-Length: " + length + "\r\n\r\n")
            .getBytes(StandardCharsets.US_ASCII);
    out.write(head, 0, head.length);
    out.write(body, 0, body.length);
    return out.toByteArray();
  }

  private void download() {
    client.lists().download("l-1", new ByteArrayOutputStream(), null);
  }

  // --- reset mid-body ---

  @ParameterizedTest
  @ValueSource(ints = {403, 404, 500, 503})
  void aResetMidErrorBodyRaisesTheStatusMappedExceptionWithTheTextRead(int status)
      throws IOException {
    serve(
        response(
            status,
            "Content-Type: text/plain\r\n",
            100_000,
            "denied by policy partialtok".getBytes(StandardCharsets.US_ASCII)),
        false);
    assertThatThrownBy(this::download)
        .isInstanceOf(ApiException.class)
        .isNotInstanceOf(ConnectionException.class)
        .isNotInstanceOf(TimeoutException.class)
        .satisfies(
            t -> {
              final ApiException e = (ApiException) t;
              assertThat(e.httpStatus()).isEqualTo(status);
              assertThat(e.rawBody()).contains("denied by policy");
              assertThat(e.rawBody()).doesNotContain("partialtok");
            });
  }

  @Test
  void a403ResetMidBodyIsAnAuthenticationException() throws IOException {
    serve(response(403, "", 100_000, "expired link".getBytes(StandardCharsets.US_ASCII)), false);
    assertThatThrownBy(this::download).isExactlyInstanceOf(AuthenticationException.class);
  }

  @Test
  void a500ResetMidBodyIsAServerExceptionWithOutcomeKnown() throws IOException {
    serve(response(500, "", 100_000, "oops here".getBytes(StandardCharsets.US_ASCII)), false);
    assertThatThrownBy(this::download)
        .isInstanceOfSatisfying(
            ServerException.class, e -> assertThat(e.outcomeUnknown()).isFalse());
  }

  // --- failed read past the cap ---

  @Test
  void aFailedReadPastTheCapKeepsTheTextReadAndTheStatusMappedException() throws IOException {
    final StringBuilder sb = new StringBuilder();
    while (sb.length() < CAP) {
      sb.append("word ");
    }
    sb.setLength(CAP);
    serve(response(403, "", 200_000, sb.toString().getBytes(StandardCharsets.US_ASCII)), false);
    assertThatThrownBy(this::download)
        .isExactlyInstanceOf(AuthenticationException.class)
        .satisfies(
            t -> {
              final ApiException e = (ApiException) t;
              assertThat(e.httpStatus()).isEqualTo(403);
              assertThat(e.rawBody()).startsWith("word word");
            });
  }

  // --- stalled error body ---

  @Test
  @Timeout(value = 8, unit = TimeUnit.SECONDS)
  void aStalledErrorBodyEndsAtTheIdleTimeoutWithTheStatusMappedException() throws IOException {
    serve(response(403, "", 100_000, "expired link".getBytes(StandardCharsets.US_ASCII)), true);
    assertThatThrownBy(this::download)
        .isExactlyInstanceOf(AuthenticationException.class)
        .satisfies(
            t -> {
              final ApiException e = (ApiException) t;
              assertThat(e.httpStatus()).isEqualTo(403);
              assertThat(e.rawBody()).contains("expired");
            });
  }

  // --- compressed error bodies ---

  private static byte[] plain() {
    final StringBuilder sb = new StringBuilder();
    while (sb.length() < CAP - 10) {
      sb.append("a ");
    }
    // the signature straddles the 64 KiB cut
    sb.append("token=").append(SECRET).append(" tail words");
    for (int i = 0; i < 4000; i++) {
      sb.append(" more");
    }
    return sb.toString().getBytes(StandardCharsets.US_ASCII);
  }

  private static byte[] gzip(byte[] in) throws IOException {
    final ByteArrayOutputStream bos = new ByteArrayOutputStream();
    try (GZIPOutputStream g = new GZIPOutputStream(bos)) {
      g.write(in);
    }
    return bos.toByteArray();
  }

  private static byte[] deflate(byte[] in, boolean nowrap) throws IOException {
    final ByteArrayOutputStream bos = new ByteArrayOutputStream();
    try (DeflaterOutputStream d = new DeflaterOutputStream(bos, new Deflater(9, nowrap))) {
      d.write(in);
    }
    return bos.toByteArray();
  }

  private static byte[] concat(byte[] a, byte[] b) {
    final byte[] out = new byte[a.length + b.length];
    System.arraycopy(a, 0, out, 0, a.length);
    System.arraycopy(b, 0, out, a.length, b.length);
    return out;
  }

  @ParameterizedTest
  @ValueSource(strings = {"gzip", "deflate", "raw-deflate", "multi-member-gzip", "trailing-data"})
  void aCompressedLinkHostErrorBodyIsOpaqueAndLeaksNoPrefixOfTheSignature(String kind)
      throws IOException {
    final byte[] plain = plain();
    final byte[] body;
    final String encoding;
    switch (kind) {
      case "gzip":
        body = gzip(plain);
        encoding = "gzip";
        break;
      case "deflate":
        body = deflate(plain, false);
        encoding = "deflate";
        break;
      case "raw-deflate":
        body = deflate(plain, true);
        encoding = "deflate";
        break;
      case "multi-member-gzip":
        body = concat(gzip(plain), gzip(plain));
        encoding = "gzip";
        break;
      default:
        body = concat(gzip(plain), "trailing garbage".getBytes(StandardCharsets.US_ASCII));
        encoding = "gzip";
        break;
    }
    serve(
        response(
            403, "Content-Type: text/plain\r\nContent-Encoding: " + encoding + "\r\n",
            body.length, body),
        false);

    Throwable thrown = null;
    try {
      download();
    } catch (RuntimeException e) {
      thrown = e;
    }
    assertThat(thrown).isExactlyInstanceOf(AuthenticationException.class);
    assertThat(requestHeads).hasSize(1);
    assertThat(requestHeads.get(0).toLowerCase(java.util.Locale.ROOT))
        .doesNotContain("accept-encoding");
    final ApiException e = (ApiException) thrown;
    final String all =
        e.getMessage() + "|" + e + "|" + e.rawBody() + "|" + String.join("|", e.messages());
    for (int len = 4; len <= SECRET.length(); len++) {
      assertThat(all).doesNotContain(SECRET.substring(0, len));
    }
    // opaque: nothing of the inflated text is visible
    assertThat(all).doesNotContain("tail words");
  }
}
