package com.emailawesome.sdk.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * A realtime validation result. Immutable. Status and classification are kept as the raw strings
 * the API sent; fields this SDK does not model stay reachable through {@link #raw()}.
 */
public final class RealtimeResult {
  private final Map<String, Object> raw;
  private final List<MxRecord> mxRecords;
  private final List<String> ips;

  private RealtimeResult(Map<String, Object> raw) {
    this.raw = raw;
    for (final String key :
        new String[] {
          "email_address", "status", "classification", "validator", "domain", "root_domain",
          "inferred_email_provider"
        }) {
      Wire.optString(raw, key);
    }
    Wire.optString(raw, "risk_level");
    final Object deliverable = raw.get("deliverable");
    if (deliverable != null && !(deliverable instanceof Boolean)) {
      throw Wire.bad();
    }
    final List<MxRecord> mx = new ArrayList<>();
    for (final Object item : Wire.optList(raw, "mx_records")) {
      if (!(item instanceof Map)) {
        throw Wire.bad();
      }
      @SuppressWarnings("unchecked")
      final Map<String, Object> m = (Map<String, Object>) item;
      final Long pref = Wire.optInteger(m.get("pref"), Integer.MIN_VALUE, Integer.MAX_VALUE);
      final Long priority =
          Wire.optInteger(m.get("priority"), Integer.MIN_VALUE, Integer.MAX_VALUE);
      Wire.optString(m, "hostname");
      Wire.optString(m, "exchange");
      mx.add(
          new MxRecord(
              pref == null ? null : Integer.valueOf(pref.intValue()),
              (String) m.get("hostname"),
              priority == null ? null : Integer.valueOf(priority.intValue()),
              (String) m.get("exchange")));
    }
    this.mxRecords = Collections.unmodifiableList(mx);
    final List<String> ipList = new ArrayList<>();
    for (final Object item : Wire.optList(raw, "ips")) {
      if (!(item instanceof String)) {
        throw Wire.bad();
      }
      ipList.add((String) item);
    }
    this.ips = Collections.unmodifiableList(ipList);
  }

  /**
   * Builds a result from a decoded wire object (snake_case keys).
   *
   * @param wire the decoded object
   * @return the result
   * @throws IllegalArgumentException when a present field has the wrong type or is out of range
   */
  static RealtimeResult of(Map<String, Object> wire) {
    return new RealtimeResult(Validation.freezeMap(wire));
  }

  private String text(String key) {
    final Object v = raw.get(key);
    return v instanceof String ? (String) v : null;
  }

  /**
   * The address that was validated.
   *
   * @return the address, or null when absent
   */
  public String getEmailAddress() {
    return text("email_address");
  }

  /**
   * The result status, as sent.
   *
   * @return the status, or null when absent
   */
  public String getStatus() {
    return text("status");
  }

  /**
   * The classification, as sent.
   *
   * @return the classification, or null when absent
   */
  public String getClassification() {
    return text("classification");
  }

  /**
   * The MX records.
   *
   * @return an unmodifiable list, empty when absent
   */
  public List<MxRecord> getMxRecords() {
    return mxRecords;
  }

  /**
   * The validator used.
   *
   * @return the validator, or null when absent
   */
  public String getValidator() {
    return text("validator");
  }

  /**
   * The domain of the address.
   *
   * @return the domain, or null when absent
   */
  public String getDomain() {
    return text("domain");
  }

  /**
   * The root domain of the address.
   *
   * @return the root domain, or null when absent
   */
  public String getRootDomain() {
    return text("root_domain");
  }

  /**
   * The inferred email provider.
   *
   * @return the provider, or null when absent
   */
  public String getInferredEmailProvider() {
    return text("inferred_email_provider");
  }

  /**
   * Whether the address is deliverable, as sent (not computed from the status).
   *
   * @return the flag, or null when absent
   */
  public Boolean getDeliverable() {
    final Object v = raw.get("deliverable");
    return v instanceof Boolean ? (Boolean) v : null;
  }

  /**
   * The risk level, as sent. Open: unknown values are kept raw, case preserved.
   *
   * @return the risk level, or null when absent
   */
  public RiskLevel getRiskLevel() {
    final String s = text("risk_level");
    return s == null ? null : RiskLevel.of(s);
  }

  /**
   * The resolved IP addresses.
   *
   * @return an unmodifiable list, empty when absent
   */
  public List<String> getIps() {
    return ips;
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
    return o instanceof RealtimeResult && ((RealtimeResult) o).raw.equals(raw);
  }

  @Override
  public int hashCode() {
    return raw.hashCode();
  }

  @Override
  public String toString() {
    return "RealtimeResult{status="
        + getStatus()
        + ", classification="
        + getClassification()
        + ", deliverable="
        + getDeliverable()
        + ", risk_level="
        + getRiskLevel()
        + ", mx_records="
        + mxRecords.size()
        + ", ips="
        + ips.size()
        + "}";
  }
}
