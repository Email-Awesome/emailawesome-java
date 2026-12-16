package com.emailawesome.sdk.model;

import com.emailawesome.sdk.errors.BadRequestException;
import com.emailawesome.sdk.internal.Text;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Where the API delivers a validation result. The header values are customer secrets: they are
 * never included in {@link #toString()}, error messages or logs.
 */
public final class Callback {
  private static final List<String> METHODS =
      Arrays.asList("GET", "POST", "PUT", "DELETE", "HEAD", "PATCH");

  private final String url;
  private final String method;
  private final Map<String, String> headers;

  private Callback(Builder b) {
    this.url = b.url;
    this.method = b.method;
    this.headers =
        b.headers == null
            ? null
            : Collections.unmodifiableMap(new LinkedHashMap<String, String>(b.headers));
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
   * The callback URL.
   *
   * @return the URL
   */
  public String getUrl() {
    return url;
  }

  /**
   * The HTTP method the API uses to call back.
   *
   * @return one of GET, POST, PUT, DELETE, HEAD, PATCH (upper case)
   */
  public String getMethod() {
    return method;
  }

  /**
   * Headers the API sends with the callback, passed through unchanged.
   *
   * @return an unmodifiable map, or null when none were set
   */
  public Map<String, String> getHeaders() {
    return headers;
  }

  @Override
  public String toString() {
    return "Callback{method=" + method + ", headers="
        + (headers == null ? 0 : headers.size()) + " (values hidden)}";
  }

  /** Builder for {@link Callback}. */
  public static final class Builder {
    private String url;
    private String method = "POST";
    private Map<String, String> headers;

    private Builder() {}

    /**
     * Sets the callback URL (required).
     *
     * @param url the URL
     * @return this builder
     */
    public Builder url(String url) {
      this.url = url;
      return this;
    }

    /**
     * Sets the HTTP method, case-insensitive (default {@code POST}).
     *
     * @param method one of GET, POST, PUT, DELETE, HEAD, PATCH
     * @return this builder
     */
    public Builder method(String method) {
      this.method = method;
      return this;
    }

    /**
     * Sets headers the API sends with the callback.
     *
     * @param headers header names and values, passed unchanged
     * @return this builder
     */
    public Builder headers(Map<String, String> headers) {
      this.headers = headers;
      return this;
    }

    /**
     * Builds the callback.
     *
     * @return the callback
     * @throws BadRequestException when the URL is missing or the method is not allowed
     */
    public Callback build() {
      if (Text.isBlank(url)) {
        throw invalid("Callback url is required");
      }
      final String normalised = method == null ? "" : method.trim().toUpperCase(Locale.ROOT);
      if (!METHODS.contains(normalised)) {
        throw invalid(
            "Invalid callback method: must be one of GET, POST, PUT, DELETE, HEAD, PATCH");
      }
      if (headers != null) {
        for (final Map.Entry<String, String> e : headers.entrySet()) {
          if (e.getKey() == null || e.getValue() == null) {
            throw invalid("Callback header names and values must not be null");
          }
        }
      }
      method = normalised;
      return new Callback(this);
    }

    private static BadRequestException invalid(String message) {
      return new BadRequestException(
          message, 400, Collections.<String>emptyList(), Collections.<String>emptyList(), null, "");
    }
  }
}
