package com.emailawesome.sdk;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.emailawesome.sdk.StubServer.Reply;
import com.emailawesome.sdk.errors.ApiException;
import com.emailawesome.sdk.errors.TimeoutException;
import com.emailawesome.sdk.model.UploadListRequest;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Timeouts on large transfers: for streamed
 * transfers the configured timeout covers the wait for response headers, and while a body flows it
 * is an idle timeout between chunks; a stalled body raises TimeoutException. "Download links": https
 * only, http only for localhost, 127.0.0.1 and [::1].
 *
 * <p>The servers are raw sockets so a body can stall or trickle. Every case that is expected to
 * fail today runs under a hard ceiling, so a hang shows as a failure, not as a stuck build.
 */
class ListsTransferTest {

  private static final long TIMEOUT_MS = 300;
  /** Scheduling slack on top of one timeout. */
  private static final long TOLERANCE_MS = 500;
  /** How long a stalled raw server holds the connection before giving up (about 7 timeouts). */
  private static final long STALL_HOLD_MS = 2_000;

  private static final String LIST_WIRE =
      "{\"id\":\"l-1\",\"name\":\"emails.csv\",\"status\":\"PENDING\",\"total_emails\":3,"
          + "\"creation_date\":\"2026-11-01T10:00:00Z\","
          + "\"last_modification_date\":\"2026-11-01T10:00:01Z\"}";

  private final List<RawServer> raws = new CopyOnWriteArrayList<>();
  private StubServer api;

  @TempDir java.nio.file.Path dir;

  @BeforeEach
  void setUp() {
    api = new StubServer();
  }

  @AfterEach
  void tearDown() {
    for (final RawServer raw : raws) {
      raw.close();
    }
    api.close();
  }

  private EmailAwesomeClient client(String baseUrl) {
    return EmailAwesomeClient.builder()
        .apiKey("ea_test_key_123")
        .baseUrl(baseUrl)
        .timeout(Duration.ofMillis(TIMEOUT_MS))
        .maxRetries(0)
        .sleeper(d -> {})
        .jitter(() -> 0)
        .build();
  }

  private RawServer raw(InetAddress bind, Handler handler) {
    final RawServer r = new RawServer(bind, handler);
    raws.add(r);
    return r;
  }

  private void exportReplies(String link) {
    api.fallback(Reply.json(201, "{\"id\":\"e-1\",\"download_link\":\"" + link + "\"}"));
  }

  // ---- (1) download: stalled body and trickling body ----

  @Test
  void aDownloadBodyThatStallsAfterHeadersRaisesTimeoutAboutOneTimeoutAfterTheLastChunk() {
    final AtomicLong lastChunkAt = new AtomicLong();
    final RawServer link =
        raw(
            InetAddress.getLoopbackAddress(),
            s -> {
              drainRequestHead(s);
              final OutputStream out = s.getOutputStream();
              out.write(
                  "HTTP/1.1 200 OK\r\nContent-Type: text/csv\r\nContent-Length: 100000\r\n\r\n"
                      .getBytes(StandardCharsets.US_ASCII));
              out.write("email,status\n".getBytes(StandardCharsets.US_ASCII));
              out.flush();
              lastChunkAt.set(System.nanoTime());
              Thread.sleep(STALL_HOLD_MS);
            });
    exportReplies(link.url("127.0.0.1"));

    try (EmailAwesomeClient c = client(api.baseUrl())) {
      final ByteArrayOutputStream sink = new ByteArrayOutputStream();
      assertThatThrownBy(() -> c.lists().download("l-1", sink, null))
          .isInstanceOf(TimeoutException.class);
      final long sinceLastChunk = millisSince(lastChunkAt.get());
      assertThat(sinceLastChunk).isBetween(TIMEOUT_MS - 50, TIMEOUT_MS + TOLERANCE_MS);
    }
  }

  @Test
  void aDownloadBodyThatSendsAChunkEveryHalfTimeoutAndRunsThreeTimeoutsCompletes()
      throws IOException {
    final int chunks = 8; // 8 x 150 ms = 1200 ms = 4 timeouts
    final RawServer link =
        raw(
            InetAddress.getLoopbackAddress(),
            s -> {
              drainRequestHead(s);
              final OutputStream out = s.getOutputStream();
              out.write(
                  ("HTTP/1.1 200 OK\r\nContent-Type: text/csv\r\nContent-Length: "
                          + chunks * 4
                          + "\r\n\r\n")
                      .getBytes(StandardCharsets.US_ASCII));
              for (int i = 0; i < chunks; i++) {
                out.write("abc\n".getBytes(StandardCharsets.US_ASCII));
                out.flush();
                Thread.sleep(TIMEOUT_MS / 2);
              }
            });
    exportReplies(link.url("127.0.0.1"));

    try (EmailAwesomeClient c = client(api.baseUrl())) {
      final java.nio.file.Path target = dir.resolve("out.csv");
      final long start = System.nanoTime();
      c.lists().download("l-1", target, null);
      assertThat(millisSince(start)).isGreaterThanOrEqualTo(3 * TIMEOUT_MS);
      assertThat(java.nio.file.Files.readAllBytes(target)).hasSize(chunks * 4);
    }
  }

  // ---- (3) download: timeout before the first byte ----

  @Test
  void aTimeoutWhileWaitingForDownloadHeadersRaisesTimeout() {
    final RawServer link =
        raw(
            InetAddress.getLoopbackAddress(),
            s -> {
              drainRequestHead(s);
              Thread.sleep(STALL_HOLD_MS); // never answers
            });
    exportReplies(link.url("127.0.0.1"));

    try (EmailAwesomeClient c = client(api.baseUrl())) {
      final long start = System.nanoTime();
      assertThatThrownBy(() -> c.lists().download("l-1", new ByteArrayOutputStream(), null))
          .isInstanceOf(TimeoutException.class);
      assertThat(millisSince(start)).isLessThan(TIMEOUT_MS + TOLERANCE_MS);
    }
  }

  @Test
  void aTimeoutWhileWaitingForTheFirstBodyByteAfterHeadersRaisesTimeoutAboutOneTimeoutAfterTheHeaders() {
    final AtomicLong headersAt = new AtomicLong();
    final RawServer link =
        raw(
            InetAddress.getLoopbackAddress(),
            s -> {
              drainRequestHead(s);
              final OutputStream out = s.getOutputStream();
              out.write(
                  "HTTP/1.1 200 OK\r\nContent-Type: text/csv\r\nContent-Length: 100000\r\n\r\n"
                      .getBytes(StandardCharsets.US_ASCII));
              out.flush();
              headersAt.set(System.nanoTime());
              Thread.sleep(STALL_HOLD_MS); // headers, then no body byte at all
            });
    exportReplies(link.url("127.0.0.1"));

    try (EmailAwesomeClient c = client(api.baseUrl())) {
      assertThatThrownBy(() -> c.lists().download("l-1", new ByteArrayOutputStream(), null))
          .isInstanceOf(TimeoutException.class);
      assertThat(millisSince(headersAt.get())).isBetween(TIMEOUT_MS - 50, TIMEOUT_MS + TOLERANCE_MS);
    }
  }

  // ---- (2) upload: server stops reading, and a slow but progressing upload ----

  @Test
  void anUploadWhoseServerStopsReadingRaisesTimeoutAboutOneTimeoutAfterTheLastChunk() {
    final AtomicLong stoppedReadingAt = new AtomicLong();
    final RawServer server =
        raw(
            InetAddress.getLoopbackAddress(),
            s -> {
              // Read phase: every 50 ms drain everything that is available, so the client is never
              // blocked for anything close to a timeout while the server is reading.
              final long readUntil = System.nanoTime() + 2 * TIMEOUT_MS * 1_000_000L;
              final InputStream in = s.getInputStream();
              final byte[] buf = new byte[1 << 20];
              while (System.nanoTime() < readUntil) {
                do {
                  if (in.read(buf) < 0) {
                    return;
                  }
                } while (in.available() > 0);
                Thread.sleep(50);
              }
              stoppedReadingAt.set(System.nanoTime());
              Thread.sleep(STALL_HOLD_MS); // stop reading; socket buffers fill up
            });

    try (EmailAwesomeClient c = client("http://127.0.0.1:" + server.port())) {
      final InputStream endless =
          new InputStream() {
            @Override
            public int read() {
              return 'x';
            }

            @Override
            public int read(byte[] b, int off, int len) {
              java.util.Arrays.fill(b, off, off + len, (byte) 'x');
              return len;
            }
          };
      assertThatThrownBy(
              () -> c.lists().upload(UploadListRequest.builder().file(endless, "big.csv").build()))
          .isInstanceOf(TimeoutException.class);
      assertThat(stoppedReadingAt.get()).as("the SDK timed out while the server was still reading (stall not yet reached)").isNotZero();
      // Bounds a per-chunk idle timer can meet: the client's last progress is the last drain
      // (up to 50 ms before the stall, so the lower bound allows 100 ms) or the moment it finished
      // filling the kernel buffers after the stall (a short burst, covered by the upper slack).
      // A whole-call deadline fails the "stall reached" assertion above instead.
      assertThat(millisSince(stoppedReadingAt.get()))
          .isBetween(TIMEOUT_MS - 100, TIMEOUT_MS + TOLERANCE_MS + 300);
    }
  }

  @Test
  void anUploadThatSendsAChunkEveryHalfTimeoutAndRunsThreeTimeoutsCompletes() {
    final RawServer server =
        raw(
            InetAddress.getLoopbackAddress(),
            s -> {
              final InputStream in = s.getInputStream();
              final ByteArrayOutputStream seen = new ByteArrayOutputStream();
              final byte[] buf = new byte[4096];
              while (!endsWithChunkedTerminator(seen.toByteArray())) {
                final int n = in.read(buf);
                if (n < 0) {
                  return;
                }
                seen.write(buf, 0, n);
              }
              final byte[] body = LIST_WIRE.getBytes(StandardCharsets.UTF_8);
              final OutputStream out = s.getOutputStream();
              out.write(
                  ("HTTP/1.1 201 Created\r\nContent-Type: application/json\r\nContent-Length: "
                          + body.length
                          + "\r\nConnection: close\r\n\r\n")
                      .getBytes(StandardCharsets.US_ASCII));
              out.write(body);
              out.flush();
            });

    final int chunks = 8; // 8 x 150 ms = 1200 ms = 4 timeouts, but never idle for a full timeout
    final InputStream slow =
        new InputStream() {
          private int sent;

          @Override
          public int read() throws IOException {
            final byte[] one = new byte[1];
            return read(one, 0, 1) < 0 ? -1 : one[0];
          }

          @Override
          public int read(byte[] b, int off, int len) throws IOException {
            if (sent >= chunks) {
              return -1;
            }
            if (sent > 0) {
              try {
                Thread.sleep(TIMEOUT_MS / 2);
              } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException(e);
              }
            }
            sent++;
            b[off] = 'a';
            return 1;
          }
        };

    try (EmailAwesomeClient c = client("http://127.0.0.1:" + server.port())) {
      final long start = System.nanoTime();
      final var created = c.lists().upload(UploadListRequest.builder().file(slow, "slow.csv").build());
      assertThat(created.getId()).isEqualTo("l-1");
      assertThat(millisSince(start)).isGreaterThanOrEqualTo(3 * TIMEOUT_MS);
    }
  }

  // ---- (2b) upload abort: the exchange must really be torn down (fix cycle 1) ----

  /** A server that reads a little, then stops reading until released, then drains and watches. */
  private RawServer stopsReadingThenWatches(
      CountDownLatch startedReading, CountDownLatch drain, CountDownLatch sawClose) {
    return raw(
        InetAddress.getLoopbackAddress(),
        s -> {
          final InputStream in = s.getInputStream();
          final byte[] buf = new byte[1 << 16];
          if (in.read(buf) < 0) {
            sawClose.countDown();
            return;
          }
          startedReading.countDown();
          drain.await(); // not reading: socket buffers fill and the client blocks
          try {
            while (in.read(buf) >= 0) {
              // keep draining; only a closed or reset connection ends this
            }
          } catch (IOException reset) {
            // reset counts as closed
          }
          sawClose.countDown();
        });
  }

  private static InputStream endlessStream() {
    return new InputStream() {
      @Override
      public int read() {
        return 'x';
      }

      @Override
      public int read(byte[] b, int off, int len) {
        java.util.Arrays.fill(b, off, off + len, (byte) 'x');
        return len;
      }
    };
  }

  @Test
  void anInterruptedUploadClosesTheConnectionToAServerThatStoppedReading() throws Exception {
    final CountDownLatch started = new CountDownLatch(1);
    final CountDownLatch drain = new CountDownLatch(1);
    final CountDownLatch sawClose = new CountDownLatch(1);
    final RawServer server = stopsReadingThenWatches(started, drain, sawClose);
    final java.util.concurrent.atomic.AtomicReference<Throwable> failure =
        new java.util.concurrent.atomic.AtomicReference<>();

    try (EmailAwesomeClient c = client("http://127.0.0.1:" + server.port())) {
      final Thread uploader =
          new Thread(
              () -> {
                try {
                  c.lists()
                      .upload(UploadListRequest.builder().file(endlessStream(), "big.csv").build());
                } catch (Throwable t) {
                  failure.set(t);
                }
              });
      uploader.start();
      assertThat(started.await(5, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
      Thread.sleep(100);
      uploader.interrupt();
      uploader.join(2_000);
      assertThat(uploader.isAlive()).as("the interrupted upload returned").isFalse();
      assertThat(failure.get())
          .as("the interrupt is reported as a connection error")
          .isInstanceOf(com.emailawesome.sdk.errors.ConnectionException.class);
      drain.countDown();
      assertThat(sawClose.await(2 * TIMEOUT_MS, java.util.concurrent.TimeUnit.MILLISECONDS))
          .as("the server saw the connection closed within 2 timeouts of the interrupt")
          .isTrue();
    }
  }

  @Test
  void aTimedOutUploadClosesTheConnectionToAServerThatStoppedReading() throws Exception {
    final CountDownLatch started = new CountDownLatch(1);
    final CountDownLatch drain = new CountDownLatch(1);
    final CountDownLatch sawClose = new CountDownLatch(1);
    final RawServer server = stopsReadingThenWatches(started, drain, sawClose);

    try (EmailAwesomeClient c = client("http://127.0.0.1:" + server.port())) {
      assertThatThrownBy(
              () ->
                  c.lists()
                      .upload(UploadListRequest.builder().file(endlessStream(), "big.csv").build()))
          .isInstanceOf(TimeoutException.class);
      drain.countDown();
      assertThat(sawClose.await(2 * TIMEOUT_MS, java.util.concurrent.TimeUnit.MILLISECONDS))
          .as("the server saw the connection closed within 2 timeouts of the TimeoutException")
          .isTrue();
    }
  }

  // ---- (2c) upload: the server reads the whole body and never responds (fix cycle 2) ----

  @Test
  void anUploadWhoseServerReadsEverythingAndNeverRespondsRaisesTimeoutAndFreesTheConnection()
      throws Exception {
    final AtomicLong bodyDoneAt = new AtomicLong();
    final CountDownLatch sawClose = new CountDownLatch(1);
    final RawServer server =
        raw(
            InetAddress.getLoopbackAddress(),
            s -> {
              final InputStream in = s.getInputStream();
              final ByteArrayOutputStream seen = new ByteArrayOutputStream();
              final byte[] buf = new byte[4096];
              while (!endsWithChunkedTerminator(seen.toByteArray())) {
                final int n = in.read(buf);
                if (n < 0) {
                  return;
                }
                seen.write(buf, 0, n);
              }
              bodyDoneAt.set(System.nanoTime());
              try {
                while (in.read(buf) >= 0) {
                  // never respond; only a closed or reset connection ends this
                }
              } catch (IOException reset) {
                // reset counts as closed
              }
              sawClose.countDown();
            });

    try (EmailAwesomeClient c = client("http://127.0.0.1:" + server.port())) {
      final InputStream small =
          new java.io.ByteArrayInputStream("a@b.com\n".getBytes(StandardCharsets.UTF_8));
      final Throwable thrown =
          org.assertj.core.api.Assertions.catchThrowable(
              () -> c.lists().upload(UploadListRequest.builder().file(small, "s.csv").build()));
      assertThat(thrown).isInstanceOf(TimeoutException.class);
      assertThat(((TimeoutException) thrown).outcomeUnknown()).isTrue();
      assertThat(bodyDoneAt.get()).as("the server read the whole body").isNotZero();
      assertThat(millisSince(bodyDoneAt.get()))
          .isBetween(TIMEOUT_MS - 100, TIMEOUT_MS + TOLERANCE_MS);
      // JDK 16+ propagates cancel to the exchange; on 11-15 the connection is only released by the
      // last-resort cap, so it is not asserted there.
      assumeTrue(Runtime.version().feature() >= 16, "cancel propagation needs JDK 16+");
      assertThat(sawClose.await(2 * TIMEOUT_MS, java.util.concurrent.TimeUnit.MILLISECONDS))
          .as("the server saw the connection closed within 2 timeouts of the TimeoutException")
          .isTrue();
    }
  }

  // ---- (2d) the abortable upload publisher: signalling order (fix cycle 2) ----

  /** Records the signals a downstream subscriber receives, and how many run at the same time. */
  private static final class RecordingSubscriber
      implements java.util.concurrent.Flow.Subscriber<java.nio.ByteBuffer> {
    final List<String> events = new CopyOnWriteArrayList<>();
    final AtomicInteger active = new AtomicInteger();
    final AtomicInteger maxActive = new AtomicInteger();
    volatile CountDownLatch blockOnNext;
    volatile CountDownLatch inNext = new CountDownLatch(1);

    private void enter(String event) {
      events.add(event);
      maxActive.accumulateAndGet(active.incrementAndGet(), Math::max);
    }

    @Override
    public void onSubscribe(java.util.concurrent.Flow.Subscription subscription) {
      enter("onSubscribe");
      active.decrementAndGet();
    }

    @Override
    public void onNext(java.nio.ByteBuffer item) {
      enter("onNext");
      inNext.countDown();
      final CountDownLatch block = blockOnNext;
      if (block != null) {
        try {
          block.await(5, java.util.concurrent.TimeUnit.SECONDS);
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
        }
      }
      active.decrementAndGet();
    }

    @Override
    public void onError(Throwable throwable) {
      enter("onError");
      active.decrementAndGet();
    }

    @Override
    public void onComplete() {
      enter("onComplete");
      active.decrementAndGet();
    }
  }

  /** The upstream half: the subscriber the publisher hands to the wrapped publisher. */
  private static final class CapturingPublisher implements java.net.http.HttpRequest.BodyPublisher {
    volatile java.util.concurrent.Flow.Subscriber<? super java.nio.ByteBuffer> upstream;

    @Override
    public long contentLength() {
      return -1;
    }

    @Override
    public void subscribe(
        java.util.concurrent.Flow.Subscriber<? super java.nio.ByteBuffer> subscriber) {
      upstream = subscriber;
    }
  }

  private static final java.util.concurrent.Flow.Subscription NOOP_SUBSCRIPTION =
      new java.util.concurrent.Flow.Subscription() {
        @Override
        public void request(long n) {}

        @Override
        public void cancel() {}
      };

  private static java.net.http.HttpRequest.BodyPublisher abortable(
      java.net.http.HttpRequest.BodyPublisher delegate) throws Exception {
    final Class<?> type =
        Class.forName("com.emailawesome.sdk.EmailAwesomeClient$AbortablePublisher");
    final java.lang.reflect.Constructor<?> ctor =
        type.getDeclaredConstructor(java.net.http.HttpRequest.BodyPublisher.class);
    ctor.setAccessible(true);
    return (java.net.http.HttpRequest.BodyPublisher) ctor.newInstance(delegate);
  }

  private static void abort(java.net.http.HttpRequest.BodyPublisher publisher) throws Exception {
    final java.lang.reflect.Method m = publisher.getClass().getDeclaredMethod("abort");
    m.setAccessible(true);
    m.invoke(publisher);
  }

  @Test
  void anAbortBeforeOnSubscribeNeverDeliversOnErrorBeforeOnSubscribe() throws Exception {
    final CapturingPublisher upstream = new CapturingPublisher();
    final java.net.http.HttpRequest.BodyPublisher publisher = abortable(upstream);
    final RecordingSubscriber downstream = new RecordingSubscriber();
    publisher.subscribe(downstream);

    abort(publisher);
    assertThat(downstream.events).as("no signal before onSubscribe").doesNotContain("onError");

    upstream.upstream.onSubscribe(NOOP_SUBSCRIPTION);
    assertThat(downstream.events.get(0)).isEqualTo("onSubscribe");
    assertThat(downstream.events).as("the abort is not lost").contains("onError");
  }

  @Test
  void anAbortRacingOnNextNeverOverlapsSignals() throws Exception {
    final CapturingPublisher upstream = new CapturingPublisher();
    final java.net.http.HttpRequest.BodyPublisher publisher = abortable(upstream);
    final RecordingSubscriber downstream = new RecordingSubscriber();
    downstream.blockOnNext = new CountDownLatch(1);
    publisher.subscribe(downstream);
    upstream.upstream.onSubscribe(NOOP_SUBSCRIPTION);

    final Thread producer =
        new Thread(() -> upstream.upstream.onNext(java.nio.ByteBuffer.wrap(new byte[] {1})));
    producer.start();
    assertThat(downstream.inNext.await(5, java.util.concurrent.TimeUnit.SECONDS)).isTrue();

    final Thread aborter =
        new Thread(
            () -> {
              try {
                abort(publisher);
              } catch (Exception e) {
                throw new IllegalStateException(e);
              }
            });
    aborter.start();
    Thread.sleep(150);
    assertThat(downstream.events).as("onError while onNext is running").doesNotContain("onError");

    downstream.blockOnNext.countDown();
    producer.join(5_000);
    aborter.join(5_000);
    assertThat(downstream.maxActive.get()).as("overlapping signals").isEqualTo(1);
    assertThat(downstream.events).as("the abort is not lost").contains("onError");
  }

  // ---- (4) download links: http only on loopback hosts ----

  @Test
  void anHttpDownloadLinkOnANonLoopbackHostIsRejectedWithoutAnyRequestToThatHost() {
    final InetAddress external = nonLoopbackAddress();
    assumeTrue(external != null, "no non-loopback IPv4 address on this machine");
    final AtomicInteger hits = new AtomicInteger();
    final RawServer link =
        raw(
            null,
            s -> {
              hits.incrementAndGet();
              drainRequestHead(s);
              s.getOutputStream()
                  .write(
                      "HTTP/1.1 200 OK\r\nContent-Length: 4\r\nConnection: close\r\n\r\nabc\n"
                          .getBytes(StandardCharsets.US_ASCII));
            });
    exportReplies(link.url(external.getHostAddress()));

    try (EmailAwesomeClient c = client(api.baseUrl())) {
      assertThatThrownBy(() -> c.lists().download("l-1", new ByteArrayOutputStream(), null))
          .isInstanceOf(ApiException.class);
    }
    assertThat(hits.get()).as("requests that reached the link host").isZero();
  }

  @Test
  void anHttpDownloadLinkOn127002IsRejectedWithoutAnyRequestToThatHost() {
    final AtomicInteger hits = new AtomicInteger();
    final RawServer link =
        raw(
            null, // wildcard bind: 127.0.0.2 reaches it, so a wrongful request is caught
            s -> {
              hits.incrementAndGet();
              drainRequestHead(s);
              s.getOutputStream()
                  .write(
                      "HTTP/1.1 200 OK\r\nContent-Length: 4\r\nConnection: close\r\n\r\nabc\n"
                          .getBytes(StandardCharsets.US_ASCII));
            });
    exportReplies(link.url("127.0.0.2"));

    try (EmailAwesomeClient c = client(api.baseUrl())) {
      assertThatThrownBy(() -> c.lists().download("l-1", new ByteArrayOutputStream(), null))
          .isInstanceOf(ApiException.class);
    }
    assertThat(hits.get()).as("requests that reached the link host").isZero();
  }

  @Test
  void anHttpDownloadLinkOnUppercaseLocalhostIsAccepted() {
    assertLoopbackLinkAccepted(InetAddress.getLoopbackAddress(), "LOCALHOST");
  }

  @Test
  void anHttpDownloadLinkOnLocalhostIsAccepted() {
    assertLoopbackLinkAccepted(InetAddress.getLoopbackAddress(), "localhost");
  }

  @Test
  void anHttpDownloadLinkOn127001IsAccepted() {
    assertLoopbackLinkAccepted(InetAddress.getLoopbackAddress(), "127.0.0.1");
  }

  @Test
  void anHttpDownloadLinkOnIpv6LoopbackIsAccepted() throws IOException {
    final InetAddress v6 = InetAddress.getByName("::1");
    try (ServerSocket probe = new ServerSocket(0, 1, v6)) {
      assertThat(probe.isBound()).isTrue();
    } catch (IOException e) {
      assumeTrue(false, "IPv6 loopback not available");
    }
    assertLoopbackLinkAccepted(v6, "[::1]");
  }

  private void assertLoopbackLinkAccepted(InetAddress bind, String host) {
    final RawServer link =
        raw(
            bind,
            s -> {
              drainRequestHead(s);
              s.getOutputStream()
                  .write(
                      "HTTP/1.1 200 OK\r\nContent-Length: 4\r\nConnection: close\r\n\r\nabc\n"
                          .getBytes(StandardCharsets.US_ASCII));
            });
    exportReplies(link.url(host));
    try (EmailAwesomeClient c = client(api.baseUrl())) {
      final ByteArrayOutputStream sink = new ByteArrayOutputStream();
      c.lists().download("l-1", sink, null);
      assertThat(sink.toString(StandardCharsets.US_ASCII)).isEqualTo("abc\n");
    }
  }

  // ---- helpers ----

  private static long millisSince(long nanoStart) {
    return (System.nanoTime() - nanoStart) / 1_000_000L;
  }

  private static InetAddress nonLoopbackAddress() {
    try {
      final Enumeration<NetworkInterface> nics = NetworkInterface.getNetworkInterfaces();
      for (final NetworkInterface nic : Collections.list(nics)) {
        if (!nic.isUp() || nic.isLoopback()) {
          continue;
        }
        for (final InetAddress a : Collections.list(nic.getInetAddresses())) {
          if (a instanceof Inet4Address && !a.isLoopbackAddress()) {
            return a;
          }
        }
      }
    } catch (IOException ignored) {
      // fall through
    }
    return null;
  }

  private static boolean endsWithChunkedTerminator(byte[] data) {
    final String tail =
        new String(data, Math.max(0, data.length - 16), Math.min(16, data.length), StandardCharsets.ISO_8859_1);
    return tail.endsWith("0\r\n\r\n");
  }

  /** Reads the request line and headers; leaves any body unread. */
  private static void drainRequestHead(Socket s) throws IOException {
    final InputStream in = s.getInputStream();
    int state = 0;
    while (state < 4) {
      final int b = in.read();
      if (b < 0) {
        return;
      }
      if ((b == '\r' && (state == 0 || state == 2)) || (b == '\n' && (state == 1 || state == 3))) {
        state++;
      } else {
        state = b == '\r' ? 1 : 0;
      }
    }
  }

  @FunctionalInterface
  private interface Handler {
    void handle(Socket socket) throws Exception;
  }

  /** One raw TCP server; each connection is handled on its own thread. Closed with the test. */
  private static final class RawServer implements AutoCloseable {
    private final ServerSocket server;
    private final List<Socket> sockets = new CopyOnWriteArrayList<>();
    private final List<Thread> threads = new ArrayList<>();

    RawServer(InetAddress bind, Handler handler) {
      try {
        server = bind == null ? new ServerSocket(0) : new ServerSocket(0, 50, bind);
      } catch (IOException e) {
        throw new IllegalStateException(e);
      }
      final Thread acceptor =
          new Thread(
              () -> {
                while (!server.isClosed()) {
                  final Socket s;
                  try {
                    s = server.accept();
                  } catch (IOException e) {
                    return;
                  }
                  sockets.add(s);
                  final Thread t =
                      new Thread(
                          () -> {
                            try {
                              handler.handle(s);
                            } catch (Exception ignored) {
                              // client went away or server closing
                            } finally {
                              try {
                                s.close();
                              } catch (IOException ignored) {
                                // closing
                              }
                            }
                          });
                  t.setDaemon(true);
                  synchronized (threads) {
                    threads.add(t);
                  }
                  t.start();
                }
              });
      acceptor.setDaemon(true);
      acceptor.start();
      synchronized (threads) {
        threads.add(acceptor);
      }
    }

    int port() {
      return server.getLocalPort();
    }

    String url(String host) {
      return "http://" + host + ":" + port() + "/f";
    }

    @Override
    public void close() {
      try {
        server.close();
      } catch (IOException ignored) {
        // closing
      }
      for (final Socket s : sockets) {
        try {
          s.close();
        } catch (IOException ignored) {
          // closing
        }
      }
      synchronized (threads) {
        for (final Thread t : threads) {
          t.interrupt();
        }
      }
    }
  }
}
