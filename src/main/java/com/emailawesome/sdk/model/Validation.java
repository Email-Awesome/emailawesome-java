package com.emailawesome.sdk.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A validation as returned by the API or delivered in a results callback. Immutable. Fields this
 * SDK does not model stay reachable through {@link #raw()}.
 */
public final class Validation {
  private final Map<String, Object> raw;

  private Validation(Map<String, Object> raw) {
    this.raw = raw;
  }

  /**
   * Builds a validation from a decoded wire object (snake_case keys).
   *
   * @param wire the decoded object
   * @return the validation
   */
  static Validation of(Map<String, Object> wire) {
    return new Validation(freezeMap(wire));
  }

  /**
   * Freezes a value, copying each distinct container once (identity memo) so a shared reference
   * stays shared and the work is linear in distinct containers.
   */
  @SuppressWarnings("unchecked")
  static Object freeze(Object value, java.util.IdentityHashMap<Object, Object> memo) {
    final Iterable<Object> items;
    if (value instanceof Map) {
      return freezeMap((Map<String, Object>) value, memo);
    } else if (value instanceof java.util.Collection) {
      items = (java.util.Collection<Object>) value;
    } else if (value instanceof Object[]) {
      items = java.util.Arrays.asList((Object[]) value);
    } else if (value != null && value.getClass().isArray()) {
      final int n = java.lang.reflect.Array.getLength(value);
      final List<Object> copy = new ArrayList<>(n);
      for (int i = 0; i < n; i++) {
        copy.add(java.lang.reflect.Array.get(value, i));
      }
      return Collections.unmodifiableList(copy);
    } else {
      return value;
    }
    final Object known = memo.get(value);
    if (known != null) {
      return known;
    }
    final List<Object> copy = new ArrayList<>();
    for (final Object item : items) {
      copy.add(freeze(item, memo));
    }
    final List<Object> frozen = Collections.unmodifiableList(copy);
    memo.put(value, frozen);
    return frozen;
  }

  /**
   * Copies a wire map into an unmodifiable map, recursively: nested maps and lists are copied the
   * same way, sets and arrays become unmodifiable lists, and every other value (strings, numbers,
   * booleans, null) is kept as is. Key order is preserved. The input is never modified or aliased.
   *
   * @param map the decoded wire map
   * @return an unmodifiable deep copy
   */
  static Map<String, Object> freezeMap(Map<String, Object> map) {
    return freezeMap(map, new java.util.IdentityHashMap<>());
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> freezeMap(
      Map<String, Object> map, java.util.IdentityHashMap<Object, Object> memo) {
    final Object known = memo.get(map);
    if (known != null) {
      return (Map<String, Object>) known;
    }
    final Map<String, Object> copy = new LinkedHashMap<>();
    for (final Map.Entry<String, Object> e : map.entrySet()) {
      copy.put(e.getKey(), freeze(e.getValue(), memo));
    }
    final Map<String, Object> frozen = Collections.unmodifiableMap(copy);
    memo.put(map, frozen);
    return frozen;
  }

  private String text(String key) {
    final Object v = raw.get(key);
    return v instanceof String ? (String) v : null;
  }

  /**
   * The validation id.
   *
   * @return the id, or null when absent
   */
  public String getId() {
    return text("id");
  }

  /**
   * The validation status.
   *
   * @return the status, or null when absent
   */
  public ValidationStatus getStatus() {
    final String s = text("status");
    return s == null ? null : ValidationStatus.of(s);
  }

  /**
   * The address that was validated.
   *
   * @return the email address, or null when absent
   */
  public String getEmailAddress() {
    return text("email_address");
  }

  /**
   * The verdict for the address.
   *
   * @return the status, or null when absent
   */
  public EmailAddressStatus getEmailAddressStatus() {
    final String s = text("email_address_status");
    return s == null ? null : EmailAddressStatus.of(s);
  }

  /**
   * Creation timestamp as sent by the API.
   *
   * @return the timestamp string, or null when absent
   */
  public String getCreationDate() {
    return text("creation_date");
  }

  /**
   * Last modification timestamp as sent by the API.
   *
   * @return the timestamp string, or null when absent
   */
  public String getLastModificationDate() {
    return text("last_modification_date");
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
    return o instanceof Validation && ((Validation) o).raw.equals(raw);
  }

  @Override
  public int hashCode() {
    return raw.hashCode();
  }

  @Override
  public String toString() {
    return "Validation{id="
        + getId()
        + ", status="
        + getStatus()
        + ", email_address_status="
        + getEmailAddressStatus()
        + "}";
  }
}
