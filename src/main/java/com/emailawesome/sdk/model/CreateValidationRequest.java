package com.emailawesome.sdk.model;

import com.emailawesome.sdk.errors.BadRequestException;
import java.util.Collections;

/** Input of {@code client.validations().create(...)}. */
public final class CreateValidationRequest {
  private final String email;
  private final Callback callback;
  private final boolean forceCacheRefresh;

  private CreateValidationRequest(Builder b) {
    this.email = b.email;
    this.callback = b.callback;
    this.forceCacheRefresh = b.forceCacheRefresh;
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
   * The address to validate.
   *
   * @return the email
   */
  public String getEmail() {
    return email;
  }

  /**
   * Where to deliver the result.
   *
   * @return the callback, or null when none was set
   */
  public Callback getCallback() {
    return callback;
  }

  /**
   * Whether to bypass cached results.
   *
   * @return true to refresh (default false)
   */
  public boolean isForceCacheRefresh() {
    return forceCacheRefresh;
  }

  @Override
  public String toString() {
    return "CreateValidationRequest{callback=" + callback + ", forceCacheRefresh="
        + forceCacheRefresh + "}";
  }

  /** Builder for {@link CreateValidationRequest}. */
  public static final class Builder {
    private String email;
    private Callback callback;
    private boolean forceCacheRefresh;

    private Builder() {}

    /**
     * Sets the address to validate (required, not blank).
     *
     * @param email the email
     * @return this builder
     */
    public Builder email(String email) {
      this.email = email;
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
     * Sets whether to bypass cached results (default false).
     *
     * @param forceCacheRefresh true to refresh
     * @return this builder
     */
    public Builder forceCacheRefresh(boolean forceCacheRefresh) {
      this.forceCacheRefresh = forceCacheRefresh;
      return this;
    }

    /**
     * Builds the request.
     *
     * @return the request
     * @throws BadRequestException when the email is null or only Unicode White_Space
     */
    public CreateValidationRequest build() {
      if (com.emailawesome.sdk.internal.Text.isBlank(email)) {
        throw new BadRequestException(
            "Email is required",
            400,
            Collections.<String>emptyList(),
            Collections.<String>emptyList(),
            null,
            "");
      }
      return new CreateValidationRequest(this);
    }
  }
}
