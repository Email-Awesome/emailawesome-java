package com.emailawesome.sdk;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import com.emailawesome.sdk.internal.Models;
import com.emailawesome.sdk.model.AccountStatus;
import com.emailawesome.sdk.model.RealtimeResult;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Duration;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Integer wire fields (`balance`, `mx_records[].pref`) are judged by
 * value, through the internal {@code Models} factories with typed numbers.
 */
class WireIntegerTest {

  private static AccountStatus account(Object balance) {
    return Models.accountStatus(Collections.<String, Object>singletonMap("balance", balance));
  }

  private static RealtimeResult realtime(Object pref) {
    final Map<String, Object> mx = new java.util.HashMap<>();
    mx.put("pref", pref);
    mx.put("hostname", "h");
    return Models.realtime(
        Collections.<String, Object>singletonMap("mx_records", List.of(mx)));
  }

  static Stream<Arguments> balances() {
    return Stream.of(
        Arguments.of(new BigDecimal("0E+20"), 0L),
        Arguments.of(new BigDecimal("0E-5"), 0L),
        Arguments.of(BigInteger.TEN, 10L),
        Arguments.of(10f, 10L),
        Arguments.of(new BigDecimal("9223372036854775807"), Long.MAX_VALUE),
        Arguments.of(new BigDecimal("9.223372036854775807E18"), Long.MAX_VALUE));
  }

  @ParameterizedTest(name = "balance {0}")
  @MethodSource("balances")
  void balanceAccepted(Object value, long expected) {
    assertThat(account(value).getBalance()).isEqualTo(expected);
  }

  static Stream<Arguments> prefs() {
    return Stream.of(
        Arguments.of(new BigDecimal("0E+20"), 0),
        Arguments.of(new BigDecimal("0E-5"), 0),
        Arguments.of(BigInteger.TEN, 10),
        Arguments.of(10f, 10),
        Arguments.of(new BigDecimal("2147483647"), Integer.MAX_VALUE),
        Arguments.of(2.147483647E9, Integer.MAX_VALUE));
  }

  @ParameterizedTest(name = "pref {0}")
  @MethodSource("prefs")
  void prefAccepted(Object value, int expected) {
    assertThat(realtime(value).getMxRecords().get(0).getPref()).isEqualTo(expected);
  }

  static Stream<Object> badBalances() {
    return Stream.of(
        Double.POSITIVE_INFINITY,
        Double.NEGATIVE_INFINITY,
        Double.NaN,
        new BigDecimal("9223372036854775808"),
        new BigDecimal("1E-2000000000"),
        new BigDecimal("1E+2000000000"));
  }

  @ParameterizedTest(name = "balance {0}")
  @MethodSource("badBalances")
  void balanceRejectedQuickly(Object value) {
    assertTimeoutPreemptively(
        Duration.ofSeconds(1),
        () ->
            assertThatThrownBy(() -> account(value)).isInstanceOf(IllegalArgumentException.class));
  }

  static Stream<Object> badPrefs() {
    return Stream.of(
        Double.POSITIVE_INFINITY,
        Double.NaN,
        new BigDecimal("2147483648"),
        new BigDecimal("1E-2000000000"));
  }

  @ParameterizedTest(name = "pref {0}")
  @MethodSource("badPrefs")
  void prefRejectedQuickly(Object value) {
    assertTimeoutPreemptively(
        Duration.ofSeconds(1),
        () ->
            assertThatThrownBy(() -> realtime(value)).isInstanceOf(IllegalArgumentException.class));
  }
}
