package com.emailawesome.sdk.errors;

import java.util.Collections;
import java.util.List;

/**
 * The API answered with a non-2xx status. The subclass is chosen by status alone. All text is
 * redacted: the API key reads {@code [REDACTED]} and email addresses read {@code [EMAIL]}.
 */
public class ApiException extends EmailAwesomeException {
  private static final long serialVersionUID = 1L;

  private final int httpStatus;
  private final List<String> codes;
  private final List<String> messages;
  private final String requestId;
  private final String rawBody;

  /**
   * Creates the exception from already redacted values.
   *
   * @param message the exception message
   * @param httpStatus the HTTP status
   * @param codes error codes from the body, possibly empty
   * @param messages error messages from the body, possibly empty
   * @param requestId the request id from the body, or null
   * @param rawBody the redacted raw body, never null
   */
  public ApiException(
      String message,
      int httpStatus,
      List<String> codes,
      List<String> messages,
      String requestId,
      String rawBody) {
    super(message);
    this.httpStatus = httpStatus;
    this.codes = Collections.unmodifiableList(codes);
    this.messages = Collections.unmodifiableList(messages);
    this.requestId = requestId;
    this.rawBody = rawBody;
  }

  /**
   * HTTP status.
   *
   * @return the status code
   */
  public int httpStatus() {
    return httpStatus;
  }

  /**
   * Error codes.
   *
   * @return the codes, possibly empty
   */
  public List<String> codes() {
    return codes;
  }

  /**
   * Error messages.
   *
   * @return the redacted messages, possibly empty
   */
  public List<String> messages() {
    return messages;
  }

  /**
   * Request id (the {@code uuid} of the error body).
   *
   * @return the id, or null when absent
   */
  public String requestId() {
    return requestId;
  }

  /**
   * Raw response body.
   *
   * @return the redacted body, empty when the response had none or when a decoded JSON body could
   *     not be rendered back to text (the fallback is the empty string, never the unredacted body)
   */
  public String rawBody() {
    return rawBody;
  }
}
