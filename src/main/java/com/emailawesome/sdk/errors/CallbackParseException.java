package com.emailawesome.sdk.errors;

/**
 * A results callback body could not be parsed. The message is fixed: it never quotes the body or
 * the parser's own message, and the exception has no cause.
 */
public class CallbackParseException extends EmailAwesomeException {
  private static final long serialVersionUID = 1L;

  /** Creates the exception with its fixed message. */
  public CallbackParseException() {
    super("Malformed callback body");
  }
}
