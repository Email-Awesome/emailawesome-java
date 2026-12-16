package com.emailawesome.sdk.model;

import java.util.Map;

/**
 * The status of an account: credit balance, subscription and top-up settings. Immutable. Fields
 * this SDK does not model stay reachable through {@link #raw()}.
 */
public final class AccountStatus {
  private final Map<String, Object> raw;
  private final Subscription subscription;
  private final Long balance;

  private AccountStatus(Map<String, Object> raw) {
    this.raw = raw;
    this.balance = Wire.optInteger(raw.get("balance"), Long.MIN_VALUE, Long.MAX_VALUE);
    Wire.optObject(raw, "top_up");
    Wire.optObject(raw, "subscription");
    final Object sub = raw.get("subscription");
    this.subscription = sub instanceof Map ? subscriptionOf(sub) : null;
  }

  @SuppressWarnings("unchecked")
  private static Subscription subscriptionOf(Object sub) {
    return Subscription.of((Map<String, Object>) sub);
  }

  /**
   * Builds an account status from a decoded wire object (snake_case keys).
   *
   * @param wire the decoded object
   * @return the account status
   * @throws IllegalArgumentException when a present field has the wrong type or is out of range
   */
  static AccountStatus of(Map<String, Object> wire) {
    return new AccountStatus(Validation.freezeMap(wire));
  }

  /**
   * The credit balance, in whole credits.
   *
   * @return the balance, or null when absent
   */
  public Long getBalance() {
    return balance;
  }

  /**
   * The subscription.
   *
   * @return the subscription, or null when the account has none
   */
  public Subscription getSubscription() {
    return subscription;
  }

  /**
   * The top-up settings, as an opaque object whose shape this SDK does not interpret.
   *
   * @return an unmodifiable map, or null when absent
   */
  @SuppressWarnings("unchecked")
  public Map<String, Object> getTopUp() {
    final Object v = raw.get("top_up");
    return v instanceof Map ? (Map<String, Object>) v : null;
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
    return o instanceof AccountStatus && ((AccountStatus) o).raw.equals(raw);
  }

  @Override
  public int hashCode() {
    return raw.hashCode();
  }

  @Override
  public String toString() {
    return "AccountStatus{subscription=" + subscription + "}";
  }
}
