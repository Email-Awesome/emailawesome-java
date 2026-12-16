package com.emailawesome.sdk.model;

import java.util.Map;

/**
 * The active subscription on an account. Immutable. Dates are kept as the raw date-time text the
 * API sent; fields this SDK does not model stay reachable through {@link #raw()}.
 */
public final class Subscription {
  private final Map<String, Object> raw;

  private Subscription(Map<String, Object> raw) {
    this.raw = raw;
    Wire.optObject(raw, "plan");
  }

  /**
   * Builds a subscription from a decoded wire object (snake_case keys).
   *
   * @param wire the decoded object
   * @return the subscription
   * @throws IllegalArgumentException when a present field has the wrong type or is out of range
   */
  static Subscription of(Map<String, Object> wire) {
    return new Subscription(Validation.freezeMap(wire));
  }

  private String text(String key) {
    final Object v = raw.get(key);
    return v instanceof String ? (String) v : null;
  }

  /**
   * The subscription id.
   *
   * @return the id, or null when absent
   */
  public String getId() {
    return text("id");
  }

  /**
   * The plan, as an opaque object whose shape this SDK does not interpret.
   *
   * @return an unmodifiable map, or null when absent
   */
  @SuppressWarnings("unchecked")
  public Map<String, Object> getPlan() {
    final Object v = raw.get("plan");
    return v instanceof Map ? (Map<String, Object>) v : null;
  }

  /**
   * The next renewal date, as the date-time text the API sent.
   *
   * @return the date-time text, or null when absent or null
   */
  public String getNextRenewalDate() {
    return text("next_renewal_date");
  }

  /**
   * Whether the subscription is set to cancel at the end of the current period.
   *
   * @return the flag, or null when absent
   */
  public Boolean getCancelAtPeriodEnd() {
    final Object v = raw.get("cancel_at_period_end");
    return v instanceof Boolean ? (Boolean) v : null;
  }

  /**
   * The scheduled cancellation date, as the date-time text the API sent.
   *
   * @return the date-time text, or null when absent or null
   */
  public String getCancelAt() {
    return text("cancel_at");
  }

  /**
   * The decoded wire object, snake_case keys, unknown fields included.
   *
   * @return an unmodifiable map
   */
  public Map<String, Object> raw() {
    return raw;
  }

  @Override
  public boolean equals(Object o) {
    return o instanceof Subscription && ((Subscription) o).raw.equals(raw);
  }

  @Override
  public int hashCode() {
    return raw.hashCode();
  }

  @Override
  public String toString() {
    return "Subscription{id=" + getId() + ", cancel_at_period_end=" + getCancelAtPeriodEnd() + "}";
  }
}
