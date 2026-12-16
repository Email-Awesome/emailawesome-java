package com.emailawesome.sdk.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/** Result of a bulk create. Immutable. Unmodelled fields stay reachable through {@link #raw()}. */
public final class BulkValidationResult {
  private final List<Validation> accepted;
  private final List<Map<String, Object>> rejected;
  private final Map<String, Object> raw;

  private BulkValidationResult(
      List<Validation> accepted, List<Map<String, Object>> rejected, Map<String, Object> raw) {
    this.accepted = accepted;
    this.rejected = rejected;
    this.raw = raw;
  }

  /**
   * Builds a result from a decoded wire object (snake_case keys).
   *
   * @param wire the decoded object
   * @return the result
   * @throws IllegalArgumentException when a present field has the wrong type or is out of range
   */
  @SuppressWarnings("unchecked")
  static BulkValidationResult of(Map<String, Object> wire) {
    final Map<String, Object> frozen = Validation.freezeMap(wire);
    final List<Validation> accepted = new ArrayList<>();
    for (final Object item : Wire.optList(frozen, "accepted_validations")) {
      Wire.validation(item);
      accepted.add(Validation.of((Map<String, Object>) item));
    }
    final List<Map<String, Object>> rejected = new ArrayList<>();
    for (final Object item : Wire.optList(frozen, "rejected_validations")) {
      if (!(item instanceof Map)) {
        throw Wire.bad();
      }
      rejected.add((Map<String, Object>) item);
    }
    return new BulkValidationResult(
        Collections.unmodifiableList(accepted), Collections.unmodifiableList(rejected), frozen);
  }

  /**
   * The validations the API accepted.
   *
   * @return an unmodifiable list
   */
  public List<Validation> getAcceptedValidations() {
    return accepted;
  }

  /**
   * The entries the API rejected, as raw decoded objects.
   *
   * @return an unmodifiable list of unmodifiable maps
   */
  public List<Map<String, Object>> getRejectedValidations() {
    return rejected;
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
    return o instanceof BulkValidationResult && ((BulkValidationResult) o).raw.equals(raw);
  }

  @Override
  public int hashCode() {
    return raw.hashCode();
  }

  @Override
  public String toString() {
    return "BulkValidationResult{accepted="
        + accepted.size()
        + ", rejected="
        + rejected.size()
        + "}";
  }
}
