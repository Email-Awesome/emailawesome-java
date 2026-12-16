package com.emailawesome.sdk.errors;

import java.util.List;

/** HTTP 5xx. */
public class ServerException extends ApiException {
  private static final long serialVersionUID = 1L;

  private final boolean outcomeUnknown;

  /**
   * Creates the exception from already redacted values.
   *
   * @param message the exception message
   * @param httpStatus the HTTP status
   * @param codes error codes
   * @param messages error messages
   * @param requestId the request id, or null
   * @param rawBody the redacted raw body
   */
  public ServerException(
      String message,
      int httpStatus,
      List<String> codes,
      List<String> messages,
      String requestId,
      String rawBody) {
    this(message, httpStatus, codes, messages, requestId, rawBody, false);
  }

  /**
   * Creates the exception from already redacted values.
   *
   * @param message the exception message
   * @param httpStatus the HTTP status
   * @param codes error codes
   * @param messages error messages
   * @param requestId the request id, or null
   * @param rawBody the redacted raw body
   * @param outcomeUnknown true when the request was unsafe, so it may have taken effect
   */
  public ServerException(
      String message,
      int httpStatus,
      List<String> codes,
      List<String> messages,
      String requestId,
      String rawBody,
      boolean outcomeUnknown) {
    super(message, httpStatus, codes, messages, requestId, rawBody);
    this.outcomeUnknown = outcomeUnknown;
  }

  /**
   * Whether the request may have been processed by the server (create, upload and realtime calls).
   *
   * @return true when the outcome is unknown
   */
  public boolean outcomeUnknown() {
    return outcomeUnknown;
  }
}
