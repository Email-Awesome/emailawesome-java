package com.emailawesome.sdk.model;

import java.util.Objects;

/** A DNS MX record in a realtime result. Immutable. */
public final class MxRecord {
  private final Integer pref;
  private final String hostname;
  private final Integer priority;
  private final String exchange;

  MxRecord(Integer pref, String hostname, Integer priority, String exchange) {
    this.pref = pref;
    this.hostname = hostname;
    this.priority = priority;
    this.exchange = exchange;
  }

  /**
   * The MX preference.
   *
   * @return the preference, or null when absent
   */
  public Integer getPref() {
    return pref;
  }

  /**
   * The MX host name.
   *
   * @return the host name, or null when absent
   */
  public String getHostname() {
    return hostname;
  }

  /**
   * The priority, as sent (not copied from the preference).
   *
   * @return the priority, or null when absent
   */
  public Integer getPriority() {
    return priority;
  }

  /**
   * The exchange host, as sent (not copied from the host name).
   *
   * @return the exchange, or null when absent
   */
  public String getExchange() {
    return exchange;
  }

  @Override
  public boolean equals(Object o) {
    return o instanceof MxRecord
        && Objects.equals(((MxRecord) o).pref, pref)
        && Objects.equals(((MxRecord) o).hostname, hostname)
        && Objects.equals(((MxRecord) o).priority, priority)
        && Objects.equals(((MxRecord) o).exchange, exchange);
  }

  @Override
  public int hashCode() {
    return Objects.hash(pref, hostname, priority, exchange);
  }

  @Override
  public String toString() {
    return "MxRecord{pref=" + pref + ", priority=" + priority + "}";
  }
}
