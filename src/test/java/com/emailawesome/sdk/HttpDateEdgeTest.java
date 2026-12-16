package com.emailawesome.sdk;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;

/**
 * HTTP-date edge rules: now plus 50 years clamps 29 Feb to 28 Feb; a
 * resolved date that does not exist (29 Feb in a non-leap year) is absent, never clamped; the
 * remaining time is rounded up from the full-precision difference.
 */
class HttpDateEdgeTest {

  @Test
  void aRfc850DateResolvingTo29FebInANonLeapYearIsAbsentNotClamped() {
    // yy=26 resolves to 2026, which has no 29 February.
    final Instant now = Instant.parse("2026-02-27T00:00:00Z");
    assertThat(RetryPolicy.parseRetryAfter("Sunday, 29-Feb-26 00:00:00 GMT", now)).isNull();
  }

  @Test
  void aRfc850DateResolvingTo29FebInALeapYearIsKept() {
    final Instant now = Instant.parse("2028-02-28T23:00:00Z");
    assertThat(RetryPolicy.parseRetryAfter("Tuesday, 29-Feb-28 00:00:00 GMT", now))
        .isEqualTo(Duration.ofHours(1));
  }

  @Test
  void aRfc850DateRolledBackAcrossACenturyToANonLeapYearIsAbsent() {
    // 29-Feb-00 near 2060 resolves to 2100 or 2000; 2100 is not a leap year, 2000 is past.
    final Instant now = Instant.parse("2060-01-01T00:00:00Z");
    assertThat(RetryPolicy.parseRetryAfter("Monday, 29-Feb-00 00:00:00 GMT", now)).isNull();
  }

  @Test
  void aDateExactlyFiftyYearsAheadIsInTheFutureAndOneSecondBeyondRollsBack() {
    final Instant now = Instant.parse("2026-11-25T12:00:00Z");
    // 2076-11-25 12:00:00 is exactly now + 50 years: kept (capped to a day).
    assertThat(RetryPolicy.parseRetryAfter("Tuesday, 25-Nov-76 12:00:00 GMT", now))
        .isEqualTo(Duration.ofDays(1));
    // one second later is more than 50 years ahead: read as 1976, which is past.
    assertThat(RetryPolicy.parseRetryAfter("Tuesday, 25-Nov-76 12:00:01 GMT", now)).isNull();
  }

  @Test
  void fiftyYearsFromA29FebNowClampsTo28Feb() {
    final Instant now = Instant.parse("2028-02-29T12:00:00Z");
    // now + 50 years = 2078-02-28T12:00:00 (clamped): the same instant is kept...
    assertThat(RetryPolicy.parseRetryAfter("Monday, 28-Feb-78 12:00:00 GMT", now))
        .isEqualTo(Duration.ofDays(1));
    // ...and one second beyond it rolls back a century (past).
    assertThat(RetryPolicy.parseRetryAfter("Monday, 28-Feb-78 12:00:01 GMT", now)).isNull();
  }

  @Test
  void theRemainingTimeIsCeiledFromTheFullPrecisionDifference() {
    // 1.9995 s remain: milliseconds truncate to 1999 and ceil to 2 s either way; use 1.0005 s.
    final Instant now = Instant.parse("1994-11-06T08:49:36.9995Z");
    // target 08:49:38 is 1.0005 s ahead: ceil = 2 s (truncating to ms first would give 1 s).
    assertThat(RetryPolicy.parseRetryAfter("Sun, 06 Nov 1994 08:49:38 GMT", now))
        .isEqualTo(Duration.ofSeconds(2));
  }

  @Test
  void aSubMillisecondRemainderStillRoundsUpToTheNextSecond() {
    final Instant now = Instant.parse("1994-11-06T08:49:36.999999999Z");
    // 1.000000001 s ahead: ceil = 2 s.
    assertThat(RetryPolicy.parseRetryAfter("Sun, 06 Nov 1994 08:49:38 GMT", now))
        .isEqualTo(Duration.ofSeconds(2));
  }

  @Test
  void anExactWholeSecondDifferenceIsNotRoundedUp() {
    final Instant now = Instant.parse("1994-11-06T08:49:36Z");
    assertThat(RetryPolicy.parseRetryAfter("Sun, 06 Nov 1994 08:49:38 GMT", now))
        .isEqualTo(Duration.ofSeconds(2));
  }
}
