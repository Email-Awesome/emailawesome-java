package com.emailawesome.sdk.errors;

/**
 * Base class of every exception thrown by the SDK. Messages never contain the API key or request
 * email addresses.
 */
public class EmailAwesomeException extends RuntimeException {
  private static final long serialVersionUID = 1L;

  /**
   * Creates the exception.
   *
   * @param message a message already free of secrets and personal data
   */
  public EmailAwesomeException(String message) {
    super(message);
  }
}
