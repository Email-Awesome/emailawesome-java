package com.emailawesome.sdk.model;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/** Status of a validation. Open: a value this SDK does not know is kept as its raw string. */
public final class ValidationStatus {
  /** Wire value {@code PENDING_BILLING}. */
  public static final ValidationStatus PENDING_BILLING = new ValidationStatus("PENDING_BILLING");

  /** Wire value {@code PENDING}. */
  public static final ValidationStatus PENDING = new ValidationStatus("PENDING");

  /** Wire value {@code IN_PROGRESS}. */
  public static final ValidationStatus IN_PROGRESS = new ValidationStatus("IN_PROGRESS");

  /** Wire value {@code COMPLETE}. */
  public static final ValidationStatus COMPLETE = new ValidationStatus("COMPLETE");

  /** Wire value {@code FAILED}. */
  public static final ValidationStatus FAILED = new ValidationStatus("FAILED");

  /** Wire value {@code FAILED_EXPIRED}. */
  public static final ValidationStatus FAILED_EXPIRED = new ValidationStatus("FAILED_EXPIRED");

  /** Wire value {@code IN_PROGRESS_EXPIRED}. */
  public static final ValidationStatus IN_PROGRESS_EXPIRED =
      new ValidationStatus("IN_PROGRESS_EXPIRED");

  /** Wire value {@code PENDING_EXPIRED}. */
  public static final ValidationStatus PENDING_EXPIRED = new ValidationStatus("PENDING_EXPIRED");

  /** Wire value {@code REJECTED_INSUFFICIENT_CREDITS}. */
  public static final ValidationStatus REJECTED_INSUFFICIENT_CREDITS =
      new ValidationStatus("REJECTED_INSUFFICIENT_CREDITS");

  /** Wire value {@code BILLING_EXPIRED}. */
  public static final ValidationStatus BILLING_EXPIRED = new ValidationStatus("BILLING_EXPIRED");

  private static final Map<String, ValidationStatus> KNOWN;

  static {
    final Map<String, ValidationStatus> m = new LinkedHashMap<>();
    m.put(PENDING_BILLING.raw, PENDING_BILLING);
    m.put(PENDING.raw, PENDING);
    m.put(IN_PROGRESS.raw, IN_PROGRESS);
    m.put(COMPLETE.raw, COMPLETE);
    m.put(FAILED.raw, FAILED);
    m.put(FAILED_EXPIRED.raw, FAILED_EXPIRED);
    m.put(IN_PROGRESS_EXPIRED.raw, IN_PROGRESS_EXPIRED);
    m.put(PENDING_EXPIRED.raw, PENDING_EXPIRED);
    m.put(REJECTED_INSUFFICIENT_CREDITS.raw, REJECTED_INSUFFICIENT_CREDITS);
    m.put(BILLING_EXPIRED.raw, BILLING_EXPIRED);
    KNOWN = Collections.unmodifiableMap(m);
  }

  private final String raw;

  private ValidationStatus(String raw) {
    this.raw = raw;
  }

  /**
   * Returns the value for a wire string: the interned constant when known, else a new value.
   *
   * @param raw the wire string
   * @return the value
   */
  public static ValidationStatus of(String raw) {
    Objects.requireNonNull(raw, "raw");
    final ValidationStatus known = KNOWN.get(raw);
    return known != null ? known : new ValidationStatus(raw);
  }

  /**
   * The wire string.
   *
   * @return the raw value
   */
  public String raw() {
    return raw;
  }

  /**
   * Pure predicate, not a polling helper: true when the status will not change again.
   *
   * @return true for COMPLETE, FAILED, the {@code *_EXPIRED} values and
   *     REJECTED_INSUFFICIENT_CREDITS
   */
  public boolean isFinal() {
    return this == COMPLETE
        || this == FAILED
        || this == FAILED_EXPIRED
        || this == IN_PROGRESS_EXPIRED
        || this == PENDING_EXPIRED
        || this == REJECTED_INSUFFICIENT_CREDITS
        || this == BILLING_EXPIRED;
  }

  @Override
  public boolean equals(Object o) {
    return o instanceof ValidationStatus && (((ValidationStatus) o).raw.equals(raw));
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
