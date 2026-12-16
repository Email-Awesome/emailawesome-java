package com.emailawesome.sdk;

import com.emailawesome.sdk.errors.ApiException;
import com.emailawesome.sdk.errors.AuthenticationException;
import com.emailawesome.sdk.errors.ConfigurationException;
import com.emailawesome.sdk.errors.ConnectionException;
import com.emailawesome.sdk.errors.TimeoutException;
import java.io.IOException;
import java.io.InputStream;
import java.io.PushbackInputStream;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CancellationException;
import java.util.concurrent.Flow;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.DoubleSupplier;
import java.util.function.Function;
import java.util.function.LongConsumer;

/**
 * Client for the Email Awesome API. Thread-safe; create one and share it. Close it when done.
 *
 * <p>The API key is read from the builder or the {@code EMAIL_AWESOME_API_KEY} environment
 * variable. The key is only ever sent to the configured base URL: redirects are never followed.
 */
public final class EmailAwesomeClient implements AutoCloseable {
  static final String DEFAULT_BASE_URL = "https://api.emailawesome.com";
  static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(30);
  static final int DEFAULT_MAX_RETRIES = 3;
  /**
   * Last-resort cap on a streamed upload, far above any healthy one. It only matters on JDK 11-15,
   * where an exchange whose body is fully sent cannot be cancelled: there it bounds a server that
   * never answers. The idle timeout, not this cap, decides what the caller sees.
   */
  private static final Duration UPLOAD_LAST_RESORT_CAP = Duration.ofHours(1);
  private static final int ERROR_BODY_LIMIT = 64 * 1024;
  static final String ENV_API_KEY = "EMAIL_AWESOME_API_KEY";
  private static final List<String> LOOPBACK_HOSTS =
      Arrays.asList("localhost", "127.0.0.1", "[::1]");

  private final String apiKey;
  private final String baseUrl;
  private final Duration timeout;
  private final int maxRetries;
  private final LongConsumer sleeper;
  private final HttpClient http;
  private final RetryPolicy retryPolicy;
  private final ErrorMapper errorMapper;
  private final String userAgent;
  private final Validations validations;
  private final Lists lists;
  private final Realtime realtime;
  private final Account account;
  private final Consumer<HttpRequest> requestObserver;
  private final Duration realtimeStandardTimeout;
  private final Duration realtimeExtendedTimeout;
  private volatile boolean closed;

  private EmailAwesomeClient(Builder b, String apiKey, String baseUrl) {
    this.apiKey = apiKey;
    this.baseUrl = baseUrl;
    this.timeout = b.timeout;
    this.maxRetries = b.maxRetries;
    this.sleeper = b.sleeper;
    this.retryPolicy = new RetryPolicy(b.maxRetries, b.jitter);
    this.errorMapper = new ErrorMapper(new Redactor(apiKey));
    this.validations = new Validations(this);
    this.lists = new Lists(this);
    this.realtime = new Realtime(this);
    this.account = new Account(this);
    this.requestObserver = b.requestObserver;
    this.realtimeStandardTimeout = b.realtimeStandardTimeout;
    this.realtimeExtendedTimeout = b.realtimeExtendedTimeout;
    this.userAgent =
        "emailawesome-java/" + Version.VALUE + " (java/" + System.getProperty("java.version") + ")";
    this.http =
        HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .followRedirects(HttpClient.Redirect.NEVER)
            .connectTimeout(b.timeout)
            .build();
  }

  /**
   * Starts a client builder.
   *
   * @return a new builder
   */
  public static Builder builder() {
    return new Builder();
  }

  /**
   * Operations on single validations: create (recommended) and get.
   *
   * @return the validations API
   */
  public Validations validations() {
    return validations;
  }

  /**
   * Operations on lists: upload, get, export link and download.
   *
   * @return the lists API
   */
  public Lists lists() {
    return lists;
  }

  /**
   * Realtime validation: a fast, single-call check. Never retried. Faster, but may be less
   * conclusive than async validation. Use async validation when accuracy matters.
   *
   * @return the realtime API
   */
  public Realtime realtime() {
    return realtime;
  }

  /**
   * Account information: the credit balance, subscription and top-up settings.
   *
   * @return the account API
   */
  public Account account() {
    return account;
  }

  Duration realtimeStandardTimeout() {
    return realtimeStandardTimeout;
  }

  Duration realtimeExtendedTimeout() {
    return realtimeExtendedTimeout;
  }

  /** Sends a never-retried JSON POST with its own timeout; {@code secrets} are redacted. */
  RawResponse sendWithTimeout(
      String path, String jsonBody, Duration requestTimeout, Collection<String> secrets) {
    final HttpRequest request =
        baseRequest(path)
            .timeout(requestTimeout)
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(jsonBody))
            .build();
    return execute(request, false, secrets);
  }

  String baseUrl() {
    return baseUrl;
  }

  Duration timeout() {
    return timeout;
  }

  int maxRetries() {
    return maxRetries;
  }

  /**
   * Sends a request. {@code path} includes any query string; {@code safe} requests are retried.
   * Returns 2xx responses and throws an {@link com.emailawesome.sdk.errors.EmailAwesomeException}
   * otherwise.
   */
  RawResponse send(String method, String path, String jsonBody, boolean safe) {
    return send(method, path, jsonBody, safe, Collections.emptyList());
  }

  /** As above; {@code secrets} (such as callback header values) are redacted from any error. */
  RawResponse send(
      String method, String path, String jsonBody, boolean safe, Collection<String> secrets) {
    return execute(buildRequest(method, path, jsonBody), safe, secrets);
  }

  /**
   * Sends a never-retried POST whose body is streamed (such as a multipart upload). There is no
   * whole-call timeout: the configured timeout is an idle timeout, reset every time the publisher
   * takes a chunk from the source, and it keeps running after the last chunk until the response
   * has arrived. A stalled upload raises a {@link TimeoutException} and an interrupted one a
   * {@link ConnectionException}, both with {@code outcomeUnknown} true.
   *
   * <p>On JDK 16+ the connection is closed at the idle timeout. On JDK 11-15 a stall while the
   * body is being sent also closes it, but a server that stops responding after the whole body was
   * sent is reported to the caller at the idle timeout while the connection is only released at a
   * one hour last-resort cap, because the JDK cannot cancel such an exchange before that.
   */
  RawResponse sendStreaming(
      String path, Function<Runnable, HttpRequest.BodyPublisher> publisher, String contentType) {
    if (closed) {
      throw new IllegalStateException("EmailAwesomeClient is closed");
    }
    final Redactor redactor = errorMapper.redactor();
    final AtomicReference<CompletableFuture<HttpResponse<String>>> inFlight =
        new AtomicReference<>();
    final AtomicReference<AbortablePublisher> body = new AtomicReference<>();
    final Runnable abort =
        () -> {
          final AbortablePublisher p = body.get();
          if (p != null) {
            p.abort();
          }
          final CompletableFuture<HttpResponse<String>> f = inFlight.get();
          if (f != null) {
            f.cancel(true);
          }
        };
    final IdleTimer timer = new IdleTimer(timeout, abort);
    final AbortablePublisher abortable = new AbortablePublisher(publisher.apply(timer::reset));
    body.set(abortable);
    final HttpRequest request =
        baseRequest(path, false)
            .timeout(UPLOAD_LAST_RESORT_CAP)
            .header("Content-Type", contentType)
            .POST(abortable)
            .build();
    final HttpResponse<String> response;
    try {
      if (requestObserver != null) {
        requestObserver.accept(request);
      }
      timer.reset();
      final CompletableFuture<HttpResponse<String>> future =
          http.sendAsync(request, HttpResponse.BodyHandlers.ofString());
      inFlight.set(future);
      if (timer.expired()) {
        abort.run();
      }
      response = future.get();
    } catch (CancellationException e) {
      throw timedOut();
    } catch (ExecutionException e) {
      if (timer.expired() || e.getCause() instanceof HttpTimeoutException) {
        throw timedOut();
      }
      throw new ConnectionException(
          "Connection failed (" + e.getCause().getClass().getSimpleName() + ")", true);
    } catch (InterruptedException e) {
      timer.stop();
      abort.run();
      Thread.currentThread().interrupt();
      throw new ConnectionException("Request interrupted", true);
    } finally {
      timer.stop();
    }
    final int status = response.statusCode();
    if (status >= 200 && status < 300) {
      return new RawResponse(status, response.body(), response);
    }
    final String retryAfterHeader = response.headers().firstValue("Retry-After").orElse(null);
    throw errorMapper.map(status, response.body(), retryAfterHeader, true, redactor);
  }

  private TimeoutException timedOut() {
    return new TimeoutException(
        "Request timed out: no progress for " + timeout.toMillis() + " ms", true);
  }

  /**
   * Wraps an upload body so it can be aborted from outside. {@code CompletableFuture.cancel} on a
   * {@code sendAsync} future only tears the exchange down from JDK 16 on; failing the body with
   * {@code onError} makes the HttpClient abort the request and close its connection on JDK 11 too,
   * as long as the body has not ended yet.
   *
   * <p>Signals to the downstream subscriber are serialised: an abort that arrives before {@code
   * onSubscribe}, before {@code subscribe} or while an {@code onNext} is running is deferred and
   * delivered once, right after that signal returns. {@link #abort()} never blocks on the
   * downstream and never throws, so it is safe to call from the idle timer thread.
   */
  static final class AbortablePublisher implements HttpRequest.BodyPublisher {
    private final HttpRequest.BodyPublisher delegate;
    private final Object lock = new Object();
    private Flow.Subscriber<? super ByteBuffer> downstream;
    private Flow.Subscription subscription;
    private boolean subscribed;
    private boolean terminated;
    private Thread owner;
    private int depth;
    private volatile boolean abortRequested;

    AbortablePublisher(HttpRequest.BodyPublisher delegate) {
      this.delegate = delegate;
    }

    @Override
    public long contentLength() {
      return delegate.contentLength();
    }

    @Override
    public void subscribe(Flow.Subscriber<? super ByteBuffer> target) {
      final boolean early;
      synchronized (lock) {
        downstream = target;
        early = abortRequested;
        if (early) {
          terminated = true;
        }
      }
      if (early) {
        // Aborted before anyone subscribed: never stream, just fail the subscription.
        try {
          target.onSubscribe(
              new Flow.Subscription() {
                @Override
                public void request(long n) {}

                @Override
                public void cancel() {}
              });
          target.onError(new IOException("Upload aborted"));
        } catch (RuntimeException ignored) {
          // the downstream is gone; nothing more to do
        }
        return;
      }
      delegate.subscribe(new Relay());
    }

    /**
     * Fails the body so the HttpClient aborts the exchange. Delivered at once when no signal is
     * running, otherwise right after the running signal returns; a no-op once the body has ended.
     */
    void abort() {
      final Flow.Subscription toCancel;
      synchronized (lock) {
        if (terminated || abortRequested) {
          return;
        }
        abortRequested = true;
        if (!subscribed || depth > 0) {
          return;
        }
        terminated = true;
        owner = Thread.currentThread();
        depth = 1;
        toCancel = subscription;
      }
      deliverAbort(toCancel);
    }

    private boolean begin(boolean terminal) {
      synchronized (lock) {
        if (terminated || (depth > 0 && owner != Thread.currentThread())) {
          return false;
        }
        owner = Thread.currentThread();
        depth++;
        if (terminal) {
          terminated = true;
        }
        return true;
      }
    }

    private void end() {
      final Flow.Subscription toCancel;
      synchronized (lock) {
        if (--depth > 0) {
          return;
        }
        owner = null;
        if (!abortRequested || !subscribed || terminated) {
          return;
        }
        terminated = true;
        owner = Thread.currentThread();
        depth = 1;
        toCancel = subscription;
      }
      deliverAbort(toCancel);
    }

    private void deliverAbort(Flow.Subscription toCancel) {
      try {
        if (toCancel != null) {
          toCancel.cancel();
        }
        downstream.onError(new IOException("Upload aborted"));
      } catch (RuntimeException ignored) {
        // never let the timer thread or a producer see a downstream failure
      } finally {
        synchronized (lock) {
          depth = 0;
          owner = null;
        }
      }
    }

    /** The subscriber handed to the wrapped publisher: forwards signals one at a time. */
    private final class Relay implements Flow.Subscriber<ByteBuffer> {
      @Override
      public void onSubscribe(Flow.Subscription s) {
        synchronized (lock) {
          if (terminated) {
            s.cancel();
            return;
          }
          owner = Thread.currentThread();
          depth++;
          subscription = s;
          subscribed = true;
        }
        try {
          downstream.onSubscribe(s);
        } finally {
          end();
        }
      }

      @Override
      public void onNext(ByteBuffer item) {
        if (abortRequested || !begin(false)) {
          return;
        }
        try {
          downstream.onNext(item);
        } finally {
          end();
        }
      }

      @Override
      public void onError(Throwable throwable) {
        if (!begin(true)) {
          return;
        }
        try {
          downstream.onError(throwable);
        } finally {
          end();
        }
      }

      @Override
      public void onComplete() {
        if (!begin(true)) {
          return;
        }
        try {
          downstream.onComplete();
        } finally {
          end();
        }
      }
    }
  }

  private RawResponse execute(HttpRequest request, boolean safe, Collection<String> secrets) {
    final Redactor redactor = errorMapper.redactor().withSecrets(secrets);
    if (closed) {
      throw new IllegalStateException("EmailAwesomeClient is closed");
    }
    final Duration effectiveTimeout = request.timeout().orElse(timeout);
    int retries = 0;
    while (true) {
      final HttpResponse<String> response;
      try {
        if (requestObserver != null) {
          requestObserver.accept(request);
        }
        response = http.send(request, HttpResponse.BodyHandlers.ofString());
      } catch (HttpTimeoutException e) {
        if (safe && retryPolicy.mayRetry(retries)) {
          sleeper.accept(retryPolicy.delayMillis(retries++, null));
          continue;
        }
        throw new TimeoutException(
            "Request timed out after " + effectiveTimeout.toMillis() + " ms", !safe);
      } catch (IOException e) {
        if (safe && retryPolicy.mayRetry(retries)) {
          sleeper.accept(retryPolicy.delayMillis(retries++, null));
          continue;
        }
        // The cause is not chained: JDK messages can carry the request URI (key-free, but may
        // hold an email).
        throw new ConnectionException(
            "Connection failed (" + e.getClass().getSimpleName() + ")", !safe);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new ConnectionException("Request interrupted", !safe);
      }

      final int status = response.statusCode();
      if (status >= 200 && status < 300) {
        return new RawResponse(status, response.body(), response);
      }
      final String retryAfterHeader = response.headers().firstValue("Retry-After").orElse(null);
      final ApiException error =
          errorMapper.map(status, response.body(), retryAfterHeader, !safe, redactor);
      if (safe && RetryPolicy.isRetryableStatus(status) && retryPolicy.mayRetry(retries)) {
        sleeper.accept(
            retryPolicy.delayMillis(retries++, RetryPolicy.parseRetryAfter(retryAfterHeader)));
        continue;
      }
      throw error;
    }
  }

  private HttpRequest.Builder baseRequest(String path) {
    return baseRequest(path, true);
  }

  private HttpRequest.Builder baseRequest(String path, boolean wholeCallTimeout) {
    final HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(baseUrl + path));
    if (wholeCallTimeout) {
      b.timeout(timeout);
    }
    return b
        .header("x-api-key", apiKey)
        .header("User-Agent", userAgent)
        .header("Accept", "application/json");
  }

  /**
   * Opens a GET of a download link and returns its body stream, positioned before the first byte.
   * The API key and cookies are never sent and redirects are never followed (a 3xx is an error).
   * The request is retried as a safe operation, but only until the first body byte has arrived.
   * The caller must close the stream.
   */
  InputStream openDownload(String link, int exportStatus) {
    final URI uri;
    try {
      uri = new URI(escapeBarePercents(link));
    } catch (URISyntaxException e) {
      throw badLink(exportStatus);
    }
    final String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
    final String host = uri.getHost();
    final boolean allowed =
        "https".equals(scheme)
            || ("http".equals(scheme)
                && host != null
                && LOOPBACK_HOSTS.contains(host.toLowerCase(Locale.ROOT)));
    if (host == null || uri.getRawUserInfo() != null || !allowed) {
      throw badLink(exportStatus);
    }
    if (closed) {
      throw new IllegalStateException("EmailAwesomeClient is closed");
    }
    final Redactor redactor = errorMapper.redactor().withSecrets(queryValues(link));
    final HttpRequest request =
        HttpRequest.newBuilder(uri)
            .timeout(timeout)
            .header("User-Agent", userAgent)
            .GET()
            .build();
    int retries = 0;
    while (true) {
      final HttpResponse<InputStream> response;
      try {
        response = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
      } catch (HttpTimeoutException e) {
        if (retryPolicy.mayRetry(retries)) {
          sleeper.accept(retryPolicy.delayMillis(retries++, null));
          continue;
        }
        throw new TimeoutException("Request timed out after " + timeout.toMillis() + " ms", false);
      } catch (IOException e) {
        if (retryPolicy.mayRetry(retries)) {
          sleeper.accept(retryPolicy.delayMillis(retries++, null));
          continue;
        }
        throw new ConnectionException(
            "Connection failed (" + e.getClass().getSimpleName() + ")", false);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new ConnectionException("Request interrupted", false);
      }
      final int status = response.statusCode();
      final InputStream body = response.body();
      if (status >= 200 && status < 300) {
        final IdleTimeoutInputStream guarded = new IdleTimeoutInputStream(body, timeout);
        final PushbackInputStream pushback = new PushbackInputStream(guarded, 1);
        try {
          final int first = pushback.read();
          if (first >= 0) {
            pushback.unread(first);
          }
          return pushback;
        } catch (TimeoutException e) {
          closeQuietly(body);
          if (retryPolicy.mayRetry(retries)) {
            sleeper.accept(retryPolicy.delayMillis(retries++, null));
            continue;
          }
          throw e;
        } catch (IOException e) {
          closeQuietly(body);
          if (retryPolicy.mayRetry(retries)) {
            sleeper.accept(retryPolicy.delayMillis(retries++, null));
            continue;
          }
          throw new ConnectionException(
              "Connection failed (" + e.getClass().getSimpleName() + ")", false);
        }
      }
      final String text = readErrorBody(body);
      final String retryAfterHeader = response.headers().firstValue("Retry-After").orElse(null);
      final ApiException error = errorMapper.map(status, text, retryAfterHeader, false, redactor);
      if (RetryPolicy.isRetryableStatus(status) && retryPolicy.mayRetry(retries)) {
        sleeper.accept(
            retryPolicy.delayMillis(retries++, RetryPolicy.parseRetryAfter(retryAfterHeader)));
        continue;
      }
      if (status == 401 || status == 403) {
        throw new AuthenticationException(
            "download link rejected (expired or invalid)",
            status,
            error.codes(),
            error.messages(),
            error.requestId(),
            error.rawBody());
      }
      throw error;
    }
  }

  /**
   * Reads the best-effort error body of a link-host answer: capped at 64 KiB and guarded by the
   * download idle timeout. Whatever the cause of a read that did not complete (cap, reset, stall,
   * corrupt body), the text read so far is kept with its final partial token dropped; nothing is
   * raised. The stream is always closed.
   */
  private String readErrorBody(InputStream raw) {
    final InputStream body = new IdleTimeoutInputStream(raw, timeout);
    final java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
    boolean complete = true;
    try {
      final byte[] buf = new byte[8192];
      while (out.size() < ERROR_BODY_LIMIT) {
        final int n = body.read(buf, 0, Math.min(buf.length, ERROR_BODY_LIMIT - out.size()));
        if (n < 0) {
          break;
        }
        out.write(buf, 0, n);
      }
      if (out.size() >= ERROR_BODY_LIMIT && body.read() >= 0) {
        complete = false;
      }
    } catch (IOException | RuntimeException e) {
      complete = false;
    } finally {
      closeQuietly(body);
    }
    final String text = new String(out.toByteArray(), StandardCharsets.UTF_8);
    return complete ? text : dropPartialToken(text);
  }

  /** After a size cut: drops the final partial token (everything after the last separator). */
  private static String dropPartialToken(String text) {
    for (int i = text.length() - 1; i >= 0; i--) {
      if (Redactor.isSeparator(text.charAt(i))) {
        return text.substring(0, i + 1);
      }
    }
    return text; // a body with no separator at all has no token boundary to cut at
  }

  /**
   * Every query value of a link (signed-URL credentials) is a secret in five forms: (1) raw as
   * written; (2) percent-decoded with {@code +} kept (RFC 3986); (3) form-decoded ({@code +} is a
   * space, {@code %2B} is {@code +}); (4) form (2) with every {@code +} read as a space; (5)
   * encodeURIComponent of form (2). A malformed {@code %} escape is left as is by the lenient
   * decoder; decoding never fails. Every value is a secret here, even a trivial one such as a host
   * name; only values shorter than the redactor's minimum length are skipped there.
   */
  private static List<String> queryValues(String link) {
    final List<String> values = new ArrayList<>();
    final int q = link.indexOf('?');
    if (q < 0) {
      return values;
    }
    final int hash = link.indexOf('#', q);
    final String query = link.substring(q + 1, hash < 0 ? link.length() : hash);
    for (final String pair : query.split("&")) {
      final int eq = pair.indexOf('=');
      if (eq < 0) {
        continue;
      }
      final String raw = pair.substring(eq + 1);
      final String keepPlus = lenientDecode(raw, false);
      values.add(raw);
      values.add(keepPlus);
      values.add(lenientDecode(raw, true));
      values.add(keepPlus.replace('+', ' '));
      values.add(Redactor.encodeUriComponent(keepPlus));
    }
    return values;
  }

  /** UTF-8 percent-decoder that keeps an invalid escape as written; optionally reads + as space. */
  static String lenientDecode(String s, boolean plusIsSpace) {
    final java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream(s.length());
    int i = 0;
    while (i < s.length()) {
      final char c = s.charAt(i);
      if (c == '%'
          && i + 2 < s.length()
          && hex(s.charAt(i + 1)) >= 0
          && hex(s.charAt(i + 2)) >= 0) {
        out.write(hex(s.charAt(i + 1)) * 16 + hex(s.charAt(i + 2)));
        i += 3;
      } else if (c == '+' && plusIsSpace) {
        out.write(' ');
        i++;
      } else {
        final int cp = s.codePointAt(i);
        final byte[] bytes = new String(Character.toChars(cp)).getBytes(StandardCharsets.UTF_8);
        out.write(bytes, 0, bytes.length);
        i += Character.charCount(cp);
      }
    }
    return new String(out.toByteArray(), StandardCharsets.UTF_8);
  }

  private static int hex(char c) {
    return Character.digit(c, 16) < 0 || c > 'f' ? -1 : Character.digit(c, 16);
  }

  /**
   * java.net.URI rejects a {@code %} that does not start a valid escape, which would refuse the
   * link and blank any error body. The request is sent with such a {@code %} as {@code %25}; the
   * secret forms are still taken from the link as written.
   */
  private static String escapeBarePercents(String link) {
    final StringBuilder b = new StringBuilder(link.length() + 8);
    for (int i = 0; i < link.length(); i++) {
      final char c = link.charAt(i);
      if (c == '%'
          && !(i + 2 < link.length()
              && hex(link.charAt(i + 1)) >= 0
              && hex(link.charAt(i + 2)) >= 0)) {
        b.append("%25");
      } else {
        b.append(c);
      }
    }
    return b.toString();
  }

  private static ApiException badLink(int status) {
    return new ApiException(
        "Unexpected download link", status, Collections.<String>emptyList(),
        Collections.<String>emptyList(), null, "");
  }

  private static void closeQuietly(InputStream in) {
    try {
      in.close();
    } catch (IOException ignored) {
      // nothing useful to do
    }
  }

  private HttpRequest buildRequest(String method, String path, String jsonBody) {
    final HttpRequest.Builder rb = baseRequest(path);
    if (jsonBody != null) {
      rb.header("Content-Type", "application/json");
      rb.method(method, HttpRequest.BodyPublishers.ofString(jsonBody));
    } else {
      rb.method(method, HttpRequest.BodyPublishers.noBody());
    }
    return rb.build();
  }

  /**
   * Marks the client closed; later requests throw {@link IllegalStateException}. Idempotent. It
   * does not abort requests already in flight, including a list download whose stream the caller is
   * still reading: those finish or time out on their own.
   */
  @Override
  public void close() {
    closed = true;
  }

  @Override
  public String toString() {
    return "EmailAwesomeClient{baseUrl=" + baseUrl + "}";
  }

  /** A successful (2xx) response. */
  static final class RawResponse {
    private final int status;
    private final String body;
    private final HttpResponse<String> response;

    RawResponse(int status, String body, HttpResponse<String> response) {
      this.status = status;
      this.body = body;
      this.response = response;
    }

    int status() {
      return status;
    }

    String body() {
      return body;
    }

    /** Header value (name case-insensitive), or null when absent. */
    String header(String name) {
      return response.headers().firstValue(name).orElse(null);
    }
  }

  /** Builder for {@link EmailAwesomeClient}. */
  public static final class Builder {
    private static final Duration MAX_TIMEOUT = Duration.ofMillis(Integer.MAX_VALUE);
    private static final int MAX_RETRIES_LIMIT = 10;
    private String apiKey;
    private String baseUrl;
    private Duration timeout = DEFAULT_TIMEOUT;
    private int maxRetries = DEFAULT_MAX_RETRIES;
    private Function<String, String> env = System::getenv;
    private LongConsumer sleeper = Builder::sleepMillis;
    private DoubleSupplier jitter = Math::random;
    private Consumer<HttpRequest> requestObserver;
    private Duration realtimeStandardTimeout = Realtime.STANDARD_TIMEOUT;
    private Duration realtimeExtendedTimeout = Realtime.EXTENDED_TIMEOUT;

    private Builder() {}

    /**
     * Sets the API key; defaults to the {@code EMAIL_AWESOME_API_KEY} environment variable.
     *
     * @param apiKey the key
     * @return this builder
     */
    public Builder apiKey(String apiKey) {
      this.apiKey = apiKey;
      return this;
    }

    /**
     * Overrides the base URL (default {@code https://api.emailawesome.com}). Plain http is only
     * accepted for localhost.
     *
     * @param baseUrl the URL
     * @return this builder
     */
    public Builder baseUrl(String baseUrl) {
      this.baseUrl = baseUrl;
      return this;
    }

    /**
     * Sets the per-attempt timeout (default 30 s). A call can take up to {@code (maxRetries + 1) x
     * timeout} plus the backoff delays between attempts.
     *
     * @param timeout a positive duration
     * @return this builder
     */
    public Builder timeout(Duration timeout) {
      this.timeout = timeout;
      return this;
    }

    /**
     * Sets the maximum number of retries for safe requests (default 3; 0 disables).
     *
     * @param maxRetries zero or more
     * @return this builder
     */
    public Builder maxRetries(int maxRetries) {
      this.maxRetries = maxRetries;
      return this;
    }

    Builder env(Function<String, String> env) {
      this.env = env;
      return this;
    }

    Builder sleeper(LongConsumer sleeper) {
      this.sleeper = sleeper;
      return this;
    }

    Builder jitter(DoubleSupplier jitter) {
      this.jitter = jitter;
      return this;
    }

    Builder requestObserver(Consumer<HttpRequest> requestObserver) {
      this.requestObserver = requestObserver;
      return this;
    }

    Builder realtimeTimeouts(Duration standard, Duration extended) {
      this.realtimeStandardTimeout = standard;
      this.realtimeExtendedTimeout = extended;
      return this;
    }

    /**
     * Validates the configuration and builds the client.
     *
     * @return the client
     * @throws ConfigurationException when the key is missing or a setting is invalid
     */
    public EmailAwesomeClient build() {
      String key = apiKey == null ? null : apiKey.trim();
      if (key == null || key.isEmpty()) {
        key = env.apply(ENV_API_KEY);
        key = key == null ? null : key.trim();
      }
      if (key == null || key.isEmpty()) {
        throw new ConfigurationException(
            "Missing API key: call apiKey(...) or set " + ENV_API_KEY);
      }
      for (int i = 0; i < key.length(); i++) {
        final char c = key.charAt(i);
        if (c < 0x21 || c > 0x7e) {
          throw new ConfigurationException(
              "API key must contain only visible ASCII characters "
                  + "(no whitespace or control characters)");
        }
      }
      checkTimeout("timeout", timeout);
      checkTimeout("realtime standard timeout", realtimeStandardTimeout);
      checkTimeout("realtime extended timeout", realtimeExtendedTimeout);
      if (maxRetries < 0 || maxRetries > MAX_RETRIES_LIMIT) {
        throw new ConfigurationException("maxRetries must be between 0 and " + MAX_RETRIES_LIMIT);
      }
      return new EmailAwesomeClient(this, key, normaliseBaseUrl(baseUrl));
    }

    private static void checkTimeout(String name, Duration value) {
      if (value == null || value.isZero() || value.isNegative()) {
        throw new ConfigurationException(name + " must be positive");
      }
      if (value.compareTo(MAX_TIMEOUT) > 0) {
        throw new ConfigurationException(name + " must be at most 2147483.647 seconds");
      }
    }

    private static String normaliseBaseUrl(String raw) {
      if (raw == null) {
        return DEFAULT_BASE_URL;
      }
      final URI uri;
      try {
        uri = new URI(raw.trim());
      } catch (URISyntaxException e) {
        throw new ConfigurationException("baseUrl is not a valid URL");
      }
      final String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
      final String host = uri.getHost();
      if (uri.getRawUserInfo() != null) {
        throw new ConfigurationException("baseUrl must not contain credentials");
      }
      if (uri.getRawQuery() != null || uri.getRawFragment() != null) {
        throw new ConfigurationException("baseUrl must not contain a query or fragment");
      }
      if (host == null || !("https".equals(scheme) || "http".equals(scheme))) {
        throw new ConfigurationException("baseUrl must be an absolute http(s) URL");
      }
      if ("http".equals(scheme) && !LOOPBACK_HOSTS.contains(host.toLowerCase(Locale.ROOT))) {
        throw new ConfigurationException(
            "baseUrl must use https (http is only allowed for localhost)");
      }
      String out =
          scheme
              + "://"
              + host.toLowerCase(Locale.ROOT)
              + (uri.getPort() >= 0 ? ":" + uri.getPort() : "")
              + (uri.getRawPath() == null ? "" : uri.getRawPath());
      while (out.endsWith("/")) {
        out = out.substring(0, out.length() - 1);
      }
      return out;
    }

    private static void sleepMillis(long millis) {
      try {
        Thread.sleep(millis);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
    }
  }
}
