package com.emailawesome.sdk;

import com.emailawesome.sdk.errors.TimeoutException;
import java.io.IOException;
import java.io.InputStream;
import java.time.Duration;

/**
 * Wraps a download body: the timer runs only while a read is waiting for data. When it passes, the
 * underlying stream is closed (which cancels the request) and the blocked read raises {@link
 * TimeoutException}.
 */
final class IdleTimeoutInputStream extends InputStream {
  private final InputStream in;
  private final IdleTimer timer;
  private final long timeoutMillis;

  IdleTimeoutInputStream(InputStream in, Duration timeout) {
    this.in = in;
    this.timeoutMillis = timeout.toMillis();
    this.timer = new IdleTimer(timeout, () -> closeQuietly(in));
  }

  @Override
  public int read() throws IOException {
    timer.reset();
    try {
      return in.read();
    } catch (IOException e) {
      if (timer.expired()) {
        throw stalled();
      }
      throw e;
    } finally {
      timer.pause();
    }
  }

  @Override
  public int read(byte[] b, int off, int len) throws IOException {
    timer.reset();
    try {
      return in.read(b, off, len);
    } catch (IOException e) {
      if (timer.expired()) {
        throw stalled();
      }
      throw e;
    } finally {
      timer.pause();
    }
  }

  private TimeoutException stalled() {
    return new TimeoutException("Download stalled for " + timeoutMillis + " ms", false);
  }

  @Override
  public int available() throws IOException {
    return in.available();
  }

  @Override
  public void close() throws IOException {
    timer.stop();
    in.close();
  }

  private static void closeQuietly(InputStream s) {
    try {
      s.close();
    } catch (IOException ignored) {
      // cancelling; nothing useful to do
    }
  }
}
