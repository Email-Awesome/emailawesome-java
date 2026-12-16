package com.emailawesome.sdk.model;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/** Verdict for an email address. Open: a value this SDK does not know is kept as its raw string. */
public final class EmailAddressStatus {
  /** Wire value {@code PENDING}. */
  public static final EmailAddressStatus PENDING = new EmailAddressStatus("PENDING");

  /** Wire value {@code VALID}. */
  public static final EmailAddressStatus VALID = new EmailAddressStatus("VALID");

  /** Wire value {@code INVALID}. */
  public static final EmailAddressStatus INVALID = new EmailAddressStatus("INVALID");

  /** Wire value {@code UNKNOWN}. */
  public static final EmailAddressStatus UNKNOWN = new EmailAddressStatus("UNKNOWN");

  /** Wire value {@code CATCH_ALL}. */
  public static final EmailAddressStatus CATCH_ALL = new EmailAddressStatus("CATCH_ALL");

  private static final Map<String, EmailAddressStatus> KNOWN;

  static {
    final Map<String, EmailAddressStatus> m = new LinkedHashMap<>();
    m.put(PENDING.raw, PENDING);
    m.put(VALID.raw, VALID);
    m.put(INVALID.raw, INVALID);
    m.put(UNKNOWN.raw, UNKNOWN);
    m.put(CATCH_ALL.raw, CATCH_ALL);
    KNOWN = Collections.unmodifiableMap(m);
  }

  private final String raw;

  private EmailAddressStatus(String raw) {
    this.raw = raw;
  }

  /**
   * Returns the value for a wire string: the interned constant when known, else a new value.
   *
   * @param raw the wire string
   * @return the value
   */
  public static EmailAddressStatus of(String raw) {
    Objects.requireNonNull(raw, "raw");
    final EmailAddressStatus known = KNOWN.get(raw);
    return known != null ? known : new EmailAddressStatus(raw);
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
    return o instanceof EmailAddressStatus && (((EmailAddressStatus) o).raw.equals(raw));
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
