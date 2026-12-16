package com.emailawesome.sdk;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.DateTimeException;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.temporal.ChronoField;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.Locale;
import java.util.Set;
import java.util.function.DoubleSupplier;

/**
 * Retry decisions and backoff: base 500 ms, factor 2, cap 8 s, full jitter, Retry-After honoured.
 */
final class RetryPolicy {
  static final long BASE_MILLIS = 500;
  static final long CAP_MILLIS = 8000;

  private final int maxRetries;
  private final DoubleSupplier jitter;

  RetryPolicy(int maxRetries, DoubleSupplier jitter) {
    this.maxRetries = maxRetries;
    this.jitter = jitter;
  }

  /** 500 is deliberately absent. */
  static boolean isRetryableStatus(int status) {
    return status == 429 || status == 502 || status == 503 || status == 504;
  }

  boolean mayRetry(int retriesDone) {
    return retriesDone < maxRetries;
  }

  /** Delay before retry number {@code retry} (0-based). */
  long delayMillis(int retry, Duration retryAfter) {
    if (retryAfter != null) {
      return Math.min(retryAfter.toMillis(), CAP_MILLIS);
    }
    final long ceiling = Math.min(CAP_MILLIS, BASE_MILLIS << Math.min(retry, 10));
    return (long) (jitter.getAsDouble() * ceiling);
  }

  static final long MAX_RETRY_AFTER_SECONDS = 86_400;

  private static final Set<String> LONG_DAYS =
      Set.of("Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday");
  private static final Set<String> SHORT_DAYS =
      Set.of("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun");
  // The weekday is validated by name only and stripped before parsing; STRICT rejects 31 Feb.
  private static final DateTimeFormatter IMF =
      new DateTimeFormatterBuilder()
          .parseStrict()
          .appendPattern("dd MMM ")
          .appendValue(ChronoField.YEAR, 4)
          .appendPattern(" HH:mm:ss 'GMT'")
          .toFormatter(Locale.ENGLISH)
          .withResolverStyle(ResolverStyle.STRICT);
  private static final DateTimeFormatter RFC850 = strict("dd-MMM-uu HH:mm:ss 'GMT'");
  private static final DateTimeFormatter ASCTIME =
      new DateTimeFormatterBuilder()
          .parseStrict()
          .appendPattern("MMM ppd HH:mm:ss ")
          .appendValue(ChronoField.YEAR, 4)
          .toFormatter(Locale.ENGLISH)
          .withResolverStyle(ResolverStyle.STRICT);

  private static DateTimeFormatter strict(String pattern) {
    return DateTimeFormatter.ofPattern(pattern, Locale.ENGLISH)
        .withResolverStyle(ResolverStyle.STRICT);
  }

  /**
   * Parses a Retry-After header, either delta-seconds (ASCII digits only) or an HTTP-date
   * (IMF-fixdate, RFC 850, asctime; all UTC). The result is whole seconds bounded to one day; null
   * when absent, junk, or a date not in the future. The retry sleep is capped separately by {@link
   * #delayMillis}.
   */
  static Duration parseRetryAfter(String value) {
    return parseRetryAfter(value, Instant.now());
  }

  static Duration parseRetryAfter(String value, Instant now) {
    if (value == null || value.isEmpty()) {
      return null;
    }
    if (isAsciiDigits(value)) {
      int start = 0;
      while (start < value.length() - 1 && value.charAt(start) == '0') {
        start++;
      }
      final String digits = value.substring(start);
      if (digits.length() > 6) {
        return Duration.ofSeconds(MAX_RETRY_AFTER_SECONDS);
      }
      return Duration.ofSeconds(Math.min(Long.parseLong(digits), MAX_RETRY_AFTER_SECONDS));
    }
    try {
      final Instant when = parseHttpDate(value, now);
      if (when == null) {
        return null;
      }
      final Duration remaining = Duration.between(now, when);
      if (remaining.isNegative() || remaining.isZero()) {
        return null;
      }
      // Rounded up from the full-precision difference.
      final long seconds = remaining.getSeconds() + (remaining.getNano() > 0 ? 1 : 0);
      return Duration.ofSeconds(Math.min(seconds, MAX_RETRY_AFTER_SECONDS));
    } catch (ArithmeticException | DateTimeException e) {
      return null;
    }
  }

  private static boolean isAsciiDigits(String value) {
    for (int i = 0; i < value.length(); i++) {
      final char c = value.charAt(i);
      if (c < '0' || c > '9') {
        return false;
      }
    }
    return true;
  }

  private static Instant parseHttpDate(String value, Instant now) {
    final int comma = value.indexOf(", ");
    if (comma > 0) {
      final String day = value.substring(0, comma);
      final String rest = value.substring(comma + 2);
      try {
        if (SHORT_DAYS.contains(day)) {
          return LocalDateTime.parse(rest, IMF).toInstant(ZoneOffset.UTC);
        }
        if (LONG_DAYS.contains(day)) {
          final LocalDateTime parsed = LocalDateTime.parse(rest, RFC850);
          // Rolling rule (RFC 9110 5.6.7): pick the century nearest the clock's year.
          final LocalDateTime nowUtc = LocalDateTime.ofInstant(now, ZoneOffset.UTC);
          final int yy = parsed.getYear() % 100;
          int year = nowUtc.getYear() / 100 * 100 + yy;
          // The comparisons clamp 29 Feb (as plusYears does); the final date does not.
          final LocalDateTime candidate = parsed.withYear(year);
          if (candidate.isAfter(nowUtc.plusYears(50))) {
            year -= 100;
          } else if (candidate.plusYears(50).isBefore(nowUtc)) {
            year += 100;
          }
          if (parsed.getMonthValue() == 2
              && parsed.getDayOfMonth() == 29
              && !java.time.Year.isLeap(year)) {
            return null; // the resolved date does not exist: absent, never clamped
          }
          return parsed.withYear(year).toInstant(ZoneOffset.UTC);
        }
      } catch (DateTimeParseException e) {
        return null;
      }
      return null;
    }
    final int space = value.indexOf(' ');
    if (space > 0 && SHORT_DAYS.contains(value.substring(0, space))) {
      try {
        return LocalDateTime.parse(value.substring(space + 1), ASCTIME).toInstant(ZoneOffset.UTC);
      } catch (DateTimeParseException e) {
        return null;
      }
    }
    return null;
  }
}
