package com.emailawesome.sdk.model;

import java.util.Objects;

/**
 * Risk level of a realtime result. Open: a value this SDK does not know is kept as its raw string.
 */
public final class RiskLevel {
  /** Wire value {@code LOW}. */
  public static final RiskLevel LOW = new RiskLevel("LOW");

  /** Wire value {@code HIGH}. */
  public static final RiskLevel HIGH = new RiskLevel("HIGH");

  private final String raw;

  private RiskLevel(String raw) {
    this.raw = raw;
  }

  /**
   * Returns the value for a wire string: the interned constant when known, else a new value. Case
   * is preserved.
   *
   * @param raw the wire string
   * @return the value
   */
  public static RiskLevel of(String raw) {
    Objects.requireNonNull(raw, "raw");
    if (LOW.raw.equals(raw)) {
      return LOW;
    }
    if (HIGH.raw.equals(raw)) {
      return HIGH;
    }
    return new RiskLevel(raw);
  }

  /**
   * The wire string.
   *
   * @return the raw value
   */
  public String raw() {
    return raw;
  }

  @Override
  public boolean equals(Object o) {
    return o instanceof RiskLevel && ((RiskLevel) o).raw.equals(raw);
  }

  @Override
  public int hashCode() {
    return raw.hashCode();
  }

  @Override
  public String toString() {
    return raw;
  }
}
