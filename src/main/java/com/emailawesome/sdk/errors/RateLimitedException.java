package com.emailawesome.sdk.errors;

import java.time.Duration;
import java.util.List;
import java.util.Optional;

/** HTTP 429 Too Many Requests. */
public class RateLimitedException extends ApiException {
  private static final long serialVersionUID = 1L;

  private final transient Optional<Duration> retryAfter;

  /**
   * Creates the exception from already redacted values.
   *
   * @param message the exception message
   * @param codes error codes
   * @param messages error messages
   * @param requestId the request id, or null
   * @param rawBody the redacted raw body
   * @param retryAfter the parsed Retry-After header, or null
   */
  public RateLimitedException(
      String message,
      List<String> codes,
      List<String> messages,
      String requestId,
      String rawBody,
      Duration retryAfter) {
    super(message, 429, codes, messages, requestId, rawBody);
    this.retryAfter = Optional.ofNullable(retryAfter);
  }

  /**
   * The Retry-After header.
   *
   * @return the delay, empty when the header is absent or unparseable
   */
  public Optional<Duration> retryAfter() {
    return retryAfter;
  }
}
