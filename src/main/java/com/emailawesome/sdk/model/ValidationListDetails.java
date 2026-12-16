package com.emailawesome.sdk.model;

import java.util.Map;

/**
 * A list with its progress and metrics, as returned by {@code client.lists().get(...)}. Immutable.
 * Fields not modelled stay reachable via {@link #raw()}.
 */
public final class ValidationListDetails {
  private final Map<String, Object> raw;

  private ValidationListDetails(Map<String, Object> raw) {
    this.raw = raw;
    Wire.optInteger(raw.get("total_emails"), Integer.MIN_VALUE, Integer.MAX_VALUE);
    checkCounts(
        raw.get("email_metrics"),
        "valid_emails",
        "invalid_emails",
        "unknown_emails",
        "catch_all_emails",
        "pending_emails");
    checkCounts(
        raw.get("validation_email_metrics"),
        "pending",
        "completed",
        "failed",
        "total",
        "in_progress");
  }

  /** Every present, non-null count must be an integer by value within the int range. */
  private static void checkCounts(Object metrics, String... keys) {
    if (metrics instanceof Map) {
      for (final String key : keys) {
        Wire.optInteger(((Map<?, ?>) metrics).get(key), Integer.MIN_VALUE, Integer.MAX_VALUE);
      }
    }
  }

  /**
   * Builds the details from a decoded wire object (snake_case keys).
   *
   * @param wire the decoded object
   * @return the details
   */
  static ValidationListDetails of(Map<String, Object> wire) {
    return new ValidationListDetails(Validation.freezeMap(wire));
  }

  private String text(String key) {
    final Object v = raw.get(key);
    return v instanceof String ? (String) v : null;
  }

  @SuppressWarnings("unchecked")
  private Map<String, Object> object(String key) {
    final Object v = raw.get(key);
    return v instanceof Map ? (Map<String, Object>) v : null;
  }

  private static Integer integer(Map<String, Object> map, String key) {
    final Object v = map.get(key);
    return v == null
        ? null
        : Integer.valueOf((int) Wire.integer(v, Integer.MIN_VALUE, Integer.MAX_VALUE));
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
   * The list name.
   *
   * @return the name, or null when absent
   */
  public String getName() {
    return text("name");
  }

  /**
   * The list status.
   *
   * @return the status, or null when absent
   */
  public ValidationStatus getStatus() {
    final String s = text("status");
    return s == null ? null : ValidationStatus.of(s);
  }

  /**
   * Progress of the validation.
   *
   * @return the progress, or null when absent
   */
  public Double getProgress() {
    final Object v = raw.get("progress");
    return v instanceof Number ? Double.valueOf(((Number) v).doubleValue()) : null;
  }

  /**
   * Counts of emails by result.
   *
   * @return the metrics, or null when absent
   */
  public EmailMetrics getEmailMetrics() {
    final Map<String, Object> m = object("email_metrics");
    return m == null ? null : new EmailMetrics(m);
  }

  /**
   * Counts of emails by processing state.
   *
   * @return the metrics, or null when absent
   */
  public ValidationMetrics getValidationEmailMetrics() {
    final Map<String, Object> m = object("validation_email_metrics");
    return m == null ? null : new ValidationMetrics(m);
  }

  /**
   * The billing transaction that paid for the list.
   *
   * @return the transaction, or null when null or absent
   */
  public BillingDebitTransaction getBillingDebitTransaction() {
    final Map<String, Object> m = object("billing_debit_transaction");
    return m == null ? null : new BillingDebitTransaction(m);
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
    final EmailMetrics em = getEmailMetrics();
    final ValidationMetrics vm = getValidationEmailMetrics();
    return "ValidationListDetails{id="
        + getId()
        + ", status="
        + getStatus()
        + ", progress="
        + getProgress()
        + ", email_metrics="
        + (em == null
            ? "null"
            : "{valid_emails="
                + em.getValidEmails()
                + ", invalid_emails="
                + em.getInvalidEmails()
                + ", unknown_emails="
                + em.getUnknownEmails()
                + ", catch_all_emails="
                + em.getCatchAllEmails()
                + ", pending_emails="
                + em.getPendingEmails()
                + "}")
        + ", validation_email_metrics="
        + (vm == null
            ? "null"
            : "{pending="
                + vm.getPending()
                + ", completed="
                + vm.getCompleted()
                + ", failed="
                + vm.getFailed()
                + ", in_progress="
                + vm.getInProgress()
                + ", total="
                + vm.getTotal()
                + "}")
        + "}";
  }

  /** Counts of emails by validation result. */
  public static final class EmailMetrics {
    private final Map<String, Object> map;

    EmailMetrics(Map<String, Object> map) {
      this.map = map;
    }

    /**
     * Valid emails.
     *
     * @return the count, or null when absent
     */
    public Integer getValidEmails() {
      return integer(map, "valid_emails");
    }

    /**
     * Invalid emails.
     *
     * @return the count, or null when absent
     */
    public Integer getInvalidEmails() {
      return integer(map, "invalid_emails");
    }

    /**
     * Emails whose result is unknown.
     *
     * @return the count, or null when absent
     */
    public Integer getUnknownEmails() {
      return integer(map, "unknown_emails");
    }

    /**
     * Emails on catch-all domains.
     *
     * @return the count, or null when absent
     */
    public Integer getCatchAllEmails() {
      return integer(map, "catch_all_emails");
    }

    /**
     * Emails still pending.
     *
     * @return the count, or null when absent
     */
    public Integer getPendingEmails() {
      return integer(map, "pending_emails");
    }
  }

  /** Counts of emails by processing state. */
  public static final class ValidationMetrics {
    private final Map<String, Object> map;

    ValidationMetrics(Map<String, Object> map) {
      this.map = map;
    }

    /**
     * Emails waiting to be processed.
     *
     * @return the count, or null when absent
     */
    public Integer getPending() {
      return integer(map, "pending");
    }

    /**
     * Emails processed.
     *
     * @return the count, or null when absent
     */
    public Integer getCompleted() {
      return integer(map, "completed");
    }

    /**
     * Emails whose processing failed.
     *
     * @return the count, or null when absent
     */
    public Integer getFailed() {
      return integer(map, "failed");
    }

    /**
     * Total emails, as sent (not computed from the other counts).
     *
     * @return the count, or null when absent
     */
    public Integer getTotal() {
      return integer(map, "total");
    }

    /**
     * Emails being processed.
     *
     * @return the count, or null when absent
     */
    public Integer getInProgress() {
      return integer(map, "in_progress");
    }
  }

  /** The billing transaction that paid for a list. */
  public static final class BillingDebitTransaction {
    private final Map<String, Object> map;

    BillingDebitTransaction(Map<String, Object> map) {
      this.map = map;
    }

    /**
     * The transaction id.
     *
     * @return the id, or null when absent
     */
    public String getId() {
      final Object v = map.get("id");
      return v instanceof String ? (String) v : null;
    }

    /**
     * The credits debited, as the decimal text the API sent.
     *
     * @return the credits, or null when absent
     */
    public String getCredits() {
      final Object v = map.get("credits");
      return v == null ? null : v.toString();
    }
  }
}
