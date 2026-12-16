package com.emailawesome.sdk.internal;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.SequenceInputStream;
import java.net.http.HttpRequest;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Flow;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Hand-built {@code multipart/form-data} body that streams a file part without ever holding it in
 * memory. Not part of the public API.
 */
public final class Multipart {
  private static final String CRLF = "\r\n";

  private final String boundary = "EmailAwesomeSdk" + UUID.randomUUID().toString().replace("-", "");
  private final List<InputStream> pieces = new ArrayList<>();
  private final StringBuilder pending = new StringBuilder();
  private final AtomicBoolean subscribed = new AtomicBoolean();
  private boolean finished;

  private static void noLineBreak(String value) {
    if (value.indexOf('\r') >= 0 || value.indexOf('\n') >= 0) {
      throw new IllegalArgumentException("A multipart value must not contain a line break");
    }
  }

  /**
   * Adds a plain text field.
   *
   * @param name the field name
   * @param value the field value
   * @return this
   * @throws IllegalArgumentException if the value contains a CR or LF
   */
  public Multipart field(String name, String value) {
    noLineBreak(value);
    pending
        .append("--").append(boundary).append(CRLF)
        .append("Content-Disposition: form-data; name=\"").append(escape(name)).append('"')
        .append(CRLF).append(CRLF)
        .append(value).append(CRLF);
    return this;
  }

  /**
   * Adds a file part whose content is read from {@code content} when the request is sent.
   *
   * @param name the field name
   * @param filename the file name reported to the server
   * @param contentType the part content type
   * @param content the content; read but never closed by this class
   * @return this
   * @throws IllegalArgumentException if the content type contains a CR or LF
   */
  public Multipart file(String name, String filename, String contentType, InputStream content) {
    noLineBreak(contentType);
    pending
        .append("--").append(boundary).append(CRLF)
        .append("Content-Disposition: form-data; name=\"").append(escape(name))
        .append("\"; filename=\"").append(escape(filename)).append('"').append(CRLF)
        .append("Content-Type: ").append(contentType).append(CRLF).append(CRLF);
    flush();
    pieces.add(new NonClosingInputStream(content));
    pending.append(CRLF);
    return this;
  }

  /**
   * The {@code Content-Type} header value, including the boundary.
   *
   * @return the header value
   */
  public String contentType() {
    return "multipart/form-data; boundary=" + boundary;
  }

  /**
   * Finishes the body and returns a publisher that streams it. Single use.
   *
   * @return the publisher
   */
  public HttpRequest.BodyPublisher publisher() {
    return publisher(() -> {});
  }

  /**
   * As {@link #publisher()}, calling {@code activity} before and after every chunk taken from the
   * source (an upload only asks for the next chunk once the previous one was written).
   *
   * @param activity called on every chunk
   * @return the publisher
   */
  public HttpRequest.BodyPublisher publisher(Runnable activity) {
    if (!finished) {
      pending.append("--").append(boundary).append("--").append(CRLF);
      flush();
      finished = true;
    }
    final List<InputStream> all = Collections.unmodifiableList(new ArrayList<>(pieces));
    final HttpRequest.BodyPublisher delegate =
        HttpRequest.BodyPublishers.ofInputStream(
            () ->
                new ActivityInputStream(
                    new SequenceInputStream(Collections.enumeration(all)), activity));
    return new HttpRequest.BodyPublisher() {
      @Override
      public long contentLength() {
        return delegate.contentLength();
      }

      @Override
      public void subscribe(Flow.Subscriber<? super ByteBuffer> subscriber) {
        if (subscribed.compareAndSet(false, true)) {
          delegate.subscribe(subscriber);
          return;
        }
        subscriber.onSubscribe(
            new Flow.Subscription() {
              @Override
              public void request(long n) {}

              @Override
              public void cancel() {}
            });
        subscriber.onError(new IOException("The upload body can be sent only once"));
      }
    };
  }

  /**
   * Signals that a one-shot source was opened a second time. Internal, not public API: it is
   * public only because {@code UploadListRequest} lives in another package; callers must not catch
   * or reference it.
   */
  public static final class ReusedException extends IllegalStateException {
    private static final long serialVersionUID = 1L;

    /** Creates the signal. */
    public ReusedException() {
      super("The request was already used and cannot be uploaded again");
    }
  }

  /** Passes reads through and ignores close, so the caller's stream stays open. */
  private static final class NonClosingInputStream extends java.io.FilterInputStream {
    NonClosingInputStream(InputStream in) {
      super(in);
    }

    @Override
    public void close() {
      // the caller owns the stream
    }
  }

  /** Reports activity around every read of the wrapped stream. */
  private static final class ActivityInputStream extends java.io.FilterInputStream {
    private final Runnable activity;

    ActivityInputStream(InputStream in, Runnable activity) {
      super(in);
      this.activity = activity;
    }

    @Override
    public int read() throws java.io.IOException {
      activity.run();
      try {
        return super.read();
      } finally {
        activity.run();
      }
    }

    @Override
    public int read(byte[] b, int off, int len) throws java.io.IOException {
      activity.run();
      try {
        return in.read(b, off, len);
      } finally {
        activity.run();
      }
    }
  }

  private void flush() {
    if (pending.length() > 0) {
      pieces.add(new ByteArrayInputStream(pending.toString().getBytes(StandardCharsets.UTF_8)));
      pending.setLength(0);
    }
  }

  /** Percent-encodes the characters that would break a quoted header parameter. */
  private static String escape(String value) {
    return value.replace("\"", "%22").replace("\r", "%0D").replace("\n", "%0A");
  }
}
