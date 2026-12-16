package com.emailawesome.sdk.smoke;

import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Smoke-suite guard: refuses an incomplete or unsafe environment before any request. The base URL
 * is required and never defaulted; the production host is refused. Messages never contain the API
 * key.
 */
final class SmokeEnv {

  static final String BASE_URL = "EMAIL_AWESOME_BASE_URL";
  static final String API_KEY = "EMAIL_AWESOME_API_KEY";
  private static final String PRODUCTION_HOST = "api.emailawesome.com";

  /** Raised when the smoke environment must not be used. */
  static final class SmokeEnvException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    SmokeEnvException(final String message) {
      super(message);
    }
  }

  /**
   * Scheme://[userinfo@]host[:port][/path|?query|#fragment]; the host is parsed by hand so trailing
   * dots survive.
   */
  private static final Pattern URL =
      Pattern.compile(
          "([A-Za-z][A-Za-z0-9+.-]*)://([^/?#@]*@)?([^/?#:@\\[\\]]+)(?::\\d*)?(?:[/?#].*)?");

  private SmokeEnv() {}

  static void check(final Map<String, String> env) {
    final String baseUrl = env.get(BASE_URL);
    if (baseUrl == null || baseUrl.isBlank()) {
      throw new SmokeEnvException(
          BASE_URL + " is required (an https URL of a non-production host); there is no default.");
    }
    final String key = env.get(API_KEY);
    if (key == null || key.isBlank()) {
      throw new SmokeEnvException(API_KEY + " is required.");
    }
    final Matcher m = URL.matcher(baseUrl.strip());
    if (!m.matches() || !"https".equalsIgnoreCase(m.group(1))) {
      throw new SmokeEnvException(BASE_URL + " must be a valid https URL.");
    }
    String host = m.group(3).toLowerCase(Locale.ROOT);
    while (host.endsWith(".")) {
      host = host.substring(0, host.length() - 1);
    }
    if (host.equals(PRODUCTION_HOST)) {
      throw new SmokeEnvException(
          BASE_URL + " points at the production host; the smoke suite refuses to run there.");
    }
    if (m.group(2) != null) {
      throw new SmokeEnvException(
          BASE_URL + " must not carry credentials; remove them from the URL.");
    }
  }
}
