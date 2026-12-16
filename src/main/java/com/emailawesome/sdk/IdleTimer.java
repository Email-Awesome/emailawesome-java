package com.emailawesome.sdk;

import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * An idle timeout for one transfer. {@link #reset()} (re)arms a single pending deadline, {@link
 * #pause()} disarms it; when the deadline passes unreset, {@code onExpire} runs once, on the
 * shared scheduler thread, so it must be quick and must not block. All timers
 * share one daemon scheduler thread, so no thread is created per read or per transfer.
 */
final class IdleTimer {
  private static final ScheduledThreadPoolExecutor SCHEDULER = newScheduler();

  private final long nanos;
  private final Runnable onExpire;
  private ScheduledFuture<?> pending;
  private long generation;
  private boolean finished;
  private volatile boolean expired;

  IdleTimer(java.time.Duration timeout, Runnable onExpire) {
    this.nanos = timeout.toNanos();
    this.onExpire = onExpire;
  }

  private static ScheduledThreadPoolExecutor newScheduler() {
    final ScheduledThreadPoolExecutor s =
        new ScheduledThreadPoolExecutor(
            1,
            r -> {
              final Thread t = new Thread(r, "emailawesome-idle-timer");
              t.setDaemon(true);
              return t;
            });
    s.setRemoveOnCancelPolicy(true);
    return s;
  }

  /** Arms the deadline one timeout from now, replacing any pending one. */
  synchronized void reset() {
    if (finished) {
      return;
    }
    if (pending != null) {
      pending.cancel(false);
    }
    final long mine = ++generation;
    pending = SCHEDULER.schedule(() -> fire(mine), nanos, TimeUnit.NANOSECONDS);
  }

  /** Disarms the deadline until the next {@link #reset()}. */
  synchronized void pause() {
    generation++;
    if (pending != null) {
      pending.cancel(false);
      pending = null;
    }
  }

  /** Disarms for good. */
  synchronized void stop() {
    finished = true;
    pause();
  }

  boolean expired() {
    return expired;
  }

  private void fire(long mine) {
    synchronized (this) {
      if (finished || mine != generation) {
        return;
      }
      finished = true;
      expired = true;
      pending = null;
    }
    onExpire.run();
  }
}
