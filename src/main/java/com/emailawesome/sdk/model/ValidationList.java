package com.emailawesome.sdk.model;

import java.util.Map;

/**
 * A list as returned by an upload. Immutable. Fields not modelled stay reachable via {@link
 * #raw()}.
 */
public final class ValidationList {
  private final Map<String, Object> raw;

  private ValidationList(Map<String, Object> raw) {
    this.raw = raw;
    Wire.optInteger(raw.get("total_emails"), Integer.MIN_VALUE, Integer.MAX_VALUE);
  }

  /**
   * Builds a list from a decoded wire object (snake_case keys).
   *
   * @param wire the decoded object
   * @return the list
   */
  static ValidationList of(Map<String, Object> wire) {
    return new ValidationList(Validation.freezeMap(wire));
  }

  private String text(String key) {
    final Object v = raw.get(key);
    return v instanceof String ? (String) v : null;
  }

  /**
   * The list id.
   *
   * @return the id, or null when absent
   */
  public String getId() {
    return text("id");
  }

  /**
   * The list name (the uploaded file name).
   *
   * @return the name, or null when absent
   */
  public String getName() {
    return text("name");
  }

  /**
   * The list status as sent by the API.
   *
   * @return the status (open value, unknown values kept raw), or null when absent
   */
  public ValidationStatus getStatus() {
    final String s = text("status");
    return s == null ? null : ValidationStatus.of(s);
  }

  /**
   * The number of emails in the list.
   *
   * @return the count, or null when absent
   */
  public Integer getTotalEmails() {
    final Object v = raw.get("total_emails");
    return v == null
        ? null
        : Integer.valueOf((int) Wire.integer(v, Integer.MIN_VALUE, Integer.MAX_VALUE));
  }

  /**
   * When the list was created, as sent by the API.
   *
   * @return the timestamp text, or null when absent
   */
  public String getCreationDate() {
    return text("creation_date");
  }

  /**
   * When the list was last modified, as sent by the API.
   *
   * @return the timestamp text, or null when absent
   */
  public String getLastModificationDate() {
    return text("last_modification_date");
  }

  /**
   * The decoded response, including fields this SDK does not model.
   *
   * @return an unmodifiable map
   */
  public Map<String, Object> raw() {
    return raw;
  }

  @Override
  public String toString() {
    return "ValidationList{id="
        + getId()
        + ", status="
        + getStatus()
        + ", total_emails="
        + getTotalEmails()
        + "}";
  }
}
