package com.emailawesome.sdk;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.emailawesome.sdk.errors.ConfigurationException;
import com.emailawesome.sdk.errors.RateLimitedException;
import com.emailawesome.sdk.StubServer.Reply;
import com.emailawesome.sdk.errors.RateLimitedException;
import java.time.Duration;
import java.time.Instant;
import java.util.TimeZone;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Retry-After table and realtime timeout validation. HTTP-date cases use
 * an injected instant, never the wall clock.
 */
class CoreParityFollowUpTest {

  /** Sun, 06 Nov 1994 08:49:37 GMT. */
  private static final Instant DATE = Instant.parse("1994-11-06T08:49:37Z");

  private static final String IMF = "Sun, 06 Nov 1994 08:49:37 GMT";
  private static final String RFC850 = "Sunday, 06-Nov-94 08:49:37 GMT";
  private static final String ASCTIME = "Sun Nov  6 08:49:37 1994";

  private static Instant ahead(long millis) {
    return DATE.minusMillis(millis);
  }

  // delta-seconds

  @Test
  void deltaSecondsWholeNumberIsKept() {
    assertThat(RetryPolicy.parseRetryAfter("120", DATE)).isEqualTo(Duration.ofSeconds(120));
  }

  @Test
  void deltaSecondsMustBeDigitsOnlyFractionCountsAsAbsent() {
    assertThat(RetryPolicy.parseRetryAfter("1.5", DATE)).isNull();
  }

  @Test
  void deltaSecondsWithSignOrJunkCountsAsAbsent() {
    assertThat(RetryPolicy.parseRetryAfter("-5", DATE)).isNull();
    assertThat(RetryPolicy.parseRetryAfter("+5", DATE)).isNull();
    assertThat(RetryPolicy.parseRetryAfter("5s", DATE)).isNull();
  }

  @Test
  void deltaSecondsAreBoundedToOneDay() {
    assertThat(RetryPolicy.parseRetryAfter("86401", DATE)).isEqualTo(Duration.ofSeconds(86_400));
  }

  @Test
  void fourHundredDigitDeltaGivesOneDayNeverOverflow() {
    final String huge = "9".repeat(400);
    assertThat(RetryPolicy.parseRetryAfter(huge, DATE)).isEqualTo(Duration.ofSeconds(86_400));
  }

  // HTTP-date

  @Test
  void httpDateNinetyPointFourSecondsAheadRoundsUpToNinetyOne() {
    assertThat(RetryPolicy.parseRetryAfter(IMF, ahead(90_400))).isEqualTo(Duration.ofSeconds(91));
  }

  @Test
  void httpDateExactWholeSecondsAheadIsNotRoundedFurther() {
    assertThat(RetryPolicy.parseRetryAfter(IMF, ahead(90_000))).isEqualTo(Duration.ofSeconds(90));
  }

  @Test
  void httpDateTwoDaysAheadIsBoundedToOneDay() {
    assertThat(RetryPolicy.parseRetryAfter(IMF, DATE.minus(Duration.ofDays(2))))
        .isEqualTo(Duration.ofSeconds(86_400));
  }

  @Test
  void httpDateInThePastCountsAsAbsent() {
    assertThat(RetryPolicy.parseRetryAfter(IMF, DATE.plusSeconds(1))).isNull();
    assertThat(RetryPolicy.parseRetryAfter(IMF, DATE)).isNull();
  }

  @Test
  void rfc850DateIsParsed() {
    assertThat(RetryPolicy.parseRetryAfter(RFC850, ahead(90_000)))
        .isEqualTo(Duration.ofSeconds(90));
  }

  @Test
  void rfc850DateInThePastCountsAsAbsent() {
    assertThat(RetryPolicy.parseRetryAfter(RFC850, DATE.plusSeconds(5))).isNull();
  }

  @Test
  void asctimeDateIsParsed() {
    assertThat(RetryPolicy.parseRetryAfter(ASCTIME, ahead(90_000)))
        .isEqualTo(Duration.ofSeconds(90));
  }

  @Test
  void asctimeDateInThePastCountsAsAbsent() {
    assertThat(RetryPolicy.parseRetryAfter(ASCTIME, DATE.plusSeconds(5))).isNull();
  }

  @Test
  void junkAndNullCountAsAbsent() {
    assertThat(RetryPolicy.parseRetryAfter(null, DATE)).isNull();
    assertThat(RetryPolicy.parseRetryAfter("soon", DATE)).isNull();
  }

  // sleep cap

  @Test
  void retrySleepIsCappedAtEightSecondsForAnyRetryAfter() {
    final RetryPolicy policy = new RetryPolicy(3, () -> 1.0);
    assertThat(policy.delayMillis(0, Duration.ofDays(1))).isEqualTo(8000);
    assertThat(policy.delayMillis(0, Duration.ofSeconds(9))).isEqualTo(8000);
    assertThat(policy.delayMillis(0, Duration.ofSeconds(3))).isEqualTo(3000);
    assertThat(policy.delayMillis(0, RetryPolicy.parseRetryAfter("9".repeat(400), DATE)))
        .isLessThanOrEqualTo(8000);
  }

  // realtimeTimeouts

  private static EmailAwesomeClient.Builder builder() {
    return EmailAwesomeClient.builder().env(name -> null).apiKey("k");
  }

  @Test
  void realtimeTimeoutsAcceptsPositiveDurations() {
    builder().realtimeTimeouts(Duration.ofSeconds(5), Duration.ofSeconds(30)).build().close();
  }

  private static final Duration OK = Duration.ofSeconds(30);

  @Test
  void realtimeTimeoutsRejectsNullAtBuild() {
    assertThatThrownBy(() -> builder().realtimeTimeouts(null, OK).build())
        .isInstanceOf(ConfigurationException.class);
    assertThatThrownBy(() -> builder().realtimeTimeouts(OK, null).build())
        .isInstanceOf(ConfigurationException.class);
  }

  @Test
  void realtimeTimeoutsRejectsZeroAtBuild() {
    assertThatThrownBy(() -> builder().realtimeTimeouts(Duration.ZERO, OK).build())
        .isInstanceOf(ConfigurationException.class);
    assertThatThrownBy(() -> builder().realtimeTimeouts(OK, Duration.ZERO).build())
        .isInstanceOf(ConfigurationException.class);
  }

  @Test
  void realtimeTimeoutsRejectsNegativeAtBuild() {
    assertThatThrownBy(() -> builder().realtimeTimeouts(Duration.ofSeconds(-1), OK).build())
        .isInstanceOf(ConfigurationException.class);
    assertThatThrownBy(() -> builder().realtimeTimeouts(OK, Duration.ofSeconds(-1)).build())
        .isInstanceOf(ConfigurationException.class);
  }

  // Retry-After additions

  @Test
  void deltaSecondsZeroIsZero() {
    assertThat(RetryPolicy.parseRetryAfter("0", DATE)).isEqualTo(Duration.ZERO);
  }

  @Test
  void deltaSecondsWithSurroundingWhitespaceCountsAsAbsent() {
    assertThat(RetryPolicy.parseRetryAfter("  120 ", DATE)).isNull();
  }

  @Test
  void surfacedRetryAfterForFourHundredDigitHeaderIsOneDay() {
    try (StubServer stub = new StubServer();
        EmailAwesomeClient client =
            EmailAwesomeClient.builder()
                .env(name -> null)
                .apiKey("k")
                .baseUrl(stub.baseUrl())
                .sleeper(millis -> {})
                .jitter(() -> 0.0)
                .build()) {
      stub.enqueue(StubServer.Reply.json(429, "{}").header("Retry-After", "9".repeat(400)));
      assertThatThrownBy(
              () -> client.send("POST", "/api/validations/email_validation", "{}", false))
          .isInstanceOfSatisfying(
              RateLimitedException.class,
              e -> assertThat(e.retryAfter()).contains(Duration.ofSeconds(86_400)));
    }
  }

  @Test
  void asctimeIsReadAsUtcRegardlessOfDefaultZone() {
    final TimeZone saved = TimeZone.getDefault();
    try {
      TimeZone.setDefault(TimeZone.getTimeZone("America/New_York"));
      final Instant now = Instant.parse("1994-11-06T08:47:37Z");
      final Duration expected = Duration.between(now, DATE);
      assertThat(RetryPolicy.parseRetryAfter(ASCTIME, now)).isEqualTo(expected);
    } finally {
      TimeZone.setDefault(saved);
    }
  }

  // Configuration table

  private static EmailAwesomeClient.Builder bare() {
    return EmailAwesomeClient.builder().env(name -> null);
  }

  @Test
  void baseUrlSchemeAndHostAreLowerCasedAndSlashDropped() {
    try (EmailAwesomeClient c = bare().apiKey("k").baseUrl("HTTPS://Api.Example.com/").build()) {
      assertThat(c.baseUrl()).isEqualTo("https://api.example.com");
    }
  }

  @Test
  void baseUrlWithUserinfoIsRejected() {
    assertThatThrownBy(() -> bare().apiKey("k").baseUrl("https://user:pw@api.example.com").build())
        .isInstanceOf(ConfigurationException.class);
    assertThatThrownBy(() -> bare().apiKey("k").baseUrl("https://user@api.example.com").build())
        .isInstanceOf(ConfigurationException.class);
  }

  @Test
  void apiKeyIsTrimmedAndAccepted() {
    bare().apiKey("  ea_key  ").build().close();
  }

  @Test
  void apiKeyWithInnerSpaceIsRejected() {
    assertThatThrownBy(() -> bare().apiKey("ea key").build())
        .isInstanceOf(ConfigurationException.class);
  }

  @Test
  void timeoutOutOfRangeIsRejected() {
    for (final Duration bad :
        new Duration[] {Duration.ZERO, Duration.ofSeconds(-1), Duration.ofMillis(2_147_483_648L)}) {
      assertThatThrownBy(() -> bare().apiKey("k").timeout(bad).build())
          .isInstanceOf(ConfigurationException.class);
    }
  }

  @Test
  void timeoutAtUpperBoundIsAccepted() {
    bare().apiKey("k").timeout(Duration.ofMillis(2_147_483_647L)).build().close();
  }

  @Test
  void maxRetriesOutsideZeroToTenIsRejected() {
    assertThatThrownBy(() -> bare().apiKey("k").maxRetries(-1).build())
        .isInstanceOf(ConfigurationException.class);
    assertThatThrownBy(() -> bare().apiKey("k").maxRetries(11).build())
        .isInstanceOf(ConfigurationException.class);
  }

  @Test
  void maxRetriesZeroAndTenAreAccepted() {
    bare().apiKey("k").maxRetries(0).build().close();
    bare().apiKey("k").maxRetries(10).build().close();
  }

  // HTTP-date bounds and shared parity rows

  @ParameterizedTest
  @ValueSource(strings = {"+999999999", "-999999999", "99999", "+2026"})
  void imfYearOtherThanFourDigitsCountsAsAbsentWithoutException(String year) {
    assertThat(RetryPolicy.parseRetryAfter("Mon, 01 Jan " + year + " 00:00:00 GMT", DATE))
        .isNull();
  }

  @ParameterizedTest
  @ValueSource(strings = {"+999999999", "-999999999", "99999", "+2026"})
  void asctimeYearOtherThanFourDigitsCountsAsAbsentWithoutException(String year) {
    assertThat(RetryPolicy.parseRetryAfter("Mon Jan  1 00:00:00 " + year, DATE)).isNull();
  }

  @Test
  void rateLimitWithHugeYearHttpDateRaisesRateLimitedWithNoRetryAfter() {
    try (StubServer stub = new StubServer();
        EmailAwesomeClient client =
            EmailAwesomeClient.builder()
                .env(name -> null)
                .apiKey("k")
                .baseUrl(stub.baseUrl())
                .maxRetries(0)
                .sleeper(ms -> {})
                .build()) {
      stub.enqueue(
          Reply.json(429, "{}").header("Retry-After", "Mon, 01 Jan +999999999 00:00:00 GMT"));
      assertThatThrownBy(() -> client.send("GET", "/x", null, true))
          .isInstanceOfSatisfying(
              RateLimitedException.class, e -> assertThat(e.retryAfter()).isEmpty());
    }
  }

  @Test
  void rfc850TwoDigitYearSixtyWithA2026ClockMeansTwentySixty() {
    final Instant now = Instant.parse("2026-11-06T08:48:07Z");
    assertThat(RetryPolicy.parseRetryAfter("Sunday, 06-Nov-60 08:49:37 GMT", now))
        .isEqualTo(Duration.ofSeconds(86_400));
  }

  @Test
  void rfc850TwoDigitYearFiveWithA2060ClockMeansTwentyOneOhFive() {
    final Instant now = Instant.parse("2060-11-06T08:48:07Z");
    assertThat(RetryPolicy.parseRetryAfter("Sunday, 06-Nov-05 08:49:37 GMT", now))
        .isEqualTo(Duration.ofSeconds(86_400));
  }

  @Test
  void nonExistentDateCountsAsAbsent() {
    final Instant now = Instant.parse("2026-01-01T00:00:00Z");
    assertThat(RetryPolicy.parseRetryAfter("Mon, 31 Feb 2026 00:00:00 GMT", now)).isNull();
  }

  @Test
  void mismatchedWeekdayIsTolerated() {
    // 06 Nov 1994 was a Sunday.
    assertThat(RetryPolicy.parseRetryAfter("Mon, 06 Nov 1994 08:49:37 GMT", ahead(90_000)))
        .isEqualTo(Duration.ofSeconds(90));
  }

  @Test
  void invalidWeekdayNameCountsAsAbsent() {
    assertThat(RetryPolicy.parseRetryAfter("Funday, 06-Nov-94 08:49:37 GMT", ahead(90_000)))
        .isNull();
    assertThat(RetryPolicy.parseRetryAfter("Sunday, 06 Nov 1994 08:49:37 GMT", ahead(90_000)))
        .isNull();
    assertThat(RetryPolicy.parseRetryAfter("Fun Nov  6 08:49:37 1994", ahead(90_000))).isNull();
  }
}
