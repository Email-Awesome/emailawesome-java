package com.emailawesome.sdk.errors;

import java.util.List;

/** HTTP 401 or 403. */
public class AuthenticationException extends ApiException {
  private static final long serialVersionUID = 1L;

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
  public AuthenticationException(
      String message,
      int httpStatus,
      List<String> codes,
      List<String> messages,
      String requestId,
      String rawBody) {
    super(message, httpStatus, codes, messages, requestId, rawBody);
  }
}
