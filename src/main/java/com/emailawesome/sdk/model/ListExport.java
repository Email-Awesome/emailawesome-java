package com.emailawesome.sdk.model;

import java.util.Map;

/** A list export: a short-lived link to the results CSV. Immutable. */
public final class ListExport {
  private final Map<String, Object> raw;

  private ListExport(Map<String, Object> raw) {
    this.raw = raw;
  }

  /**
   * Builds an export from a decoded wire object (snake_case keys).
   *
   * @param wire the decoded object
   * @return the export
   */
  static ListExport of(Map<String, Object> wire) {
    return new ListExport(Validation.freezeMap(wire));
  }

  /**
   * The export id.
   *
   * @return the id, or null when absent
   */
  public String getId() {
    final Object v = raw.get("id");
    return v instanceof String ? (String) v : null;
  }

  /**
   * The link to download the CSV from. It is signed: do not send the API key to it.
   *
   * @return the link, or null when absent
   */
  public String getDownloadLink() {
    final Object v = raw.get("download_link");
    return v instanceof String ? (String) v : null;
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
    return "ListExport{id=" + getId() + "}";
  }
}
