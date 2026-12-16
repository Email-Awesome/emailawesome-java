package com.emailawesome.sdk.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Input of {@code client.validations().createBulk(...)}. */
public final class CreateBulkValidationRequest {
  private final List<String> emails;
  private final Callback callback;
  private final String contactListId;

  private CreateBulkValidationRequest(Builder b) {
    this.emails =
        b.emails == null
            ? null
            : Collections.unmodifiableList(new ArrayList<>(b.emails));
    this.callback = b.callback;
    this.contactListId = b.contactListId;
  }

  /**
   * Starts a builder.
   *
   * @return a new builder
   */
  public static Builder builder() {
    return new Builder();
  }

  /**
   * The addresses to validate (1 to 200, checked when the request is sent).
   *
   * @return an unmodifiable list, or null when none was set
   */
  public List<String> getEmails() {
    return emails;
  }

  /**
   * Where to deliver the results.
   *
   * @return the callback, or null when none was set
   */
  public Callback getCallback() {
    return callback;
  }

  /**
   * The contact list to attach the validations to.
   *
   * @return the contact list id, or null when none was set
   */
  public String getContactListId() {
    return contactListId;
  }

  @Override
  public String toString() {
    return "CreateBulkValidationRequest{emails="
        + (emails == null ? 0 : emails.size())
        + ", callback="
        + callback
        + ", contactListId="
        + contactListId
        + "}";
  }

  /** Builder for {@link CreateBulkValidationRequest}. */
  public static final class Builder {
    private List<String> emails;
    private Callback callback;
    private String contactListId;

    private Builder() {}

    /**
     * Sets the addresses to validate (1 to 200).
     *
     * @param emails the emails
     * @return this builder
     */
    public Builder emails(List<String> emails) {
      this.emails = emails;
      return this;
    }

    /**
     * Sets the results callback (recommended).
     *
     * @param callback the callback
     * @return this builder
     */
    public Builder callback(Callback callback) {
      this.callback = callback;
      return this;
    }

    /**
     * Sets the contact list id (optional).
     *
     * @param contactListId the contact list id
     * @return this builder
     */
    public Builder contactListId(String contactListId) {
      this.contactListId = contactListId;
      return this;
    }

    /**
     * Builds the request. The email count is validated by {@code createBulk}.
     *
     * @return the request
     */
    public CreateBulkValidationRequest build() {
      return new CreateBulkValidationRequest(this);
    }
  }
}
