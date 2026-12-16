package com.emailawesome.sdk.errors;

/** A network failure (connection refused, reset, DNS or TLS error). */
public class ConnectionException extends EmailAwesomeException {
  private static final long serialVersionUID = 1L;

  private final boolean outcomeUnknown;

  /**
   * Creates the exception.
   *
   * @param message a message free of secrets and personal data
   * @param outcomeUnknown true when the request was unsafe, so it may have taken effect
   */
  public ConnectionException(String message, boolean outcomeUnknown) {
    super(message);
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
