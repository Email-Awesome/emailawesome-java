package com.emailawesome.sdk.errors;

/** Missing API key or invalid client configuration; raised before any request is sent. */
public class ConfigurationException extends EmailAwesomeException {
  private static final long serialVersionUID = 1L;

  /**
   * Creates the exception.
   *
   * @param message a message free of secrets
   */
  public ConfigurationException(String message) {
    super(message);
  }
}
