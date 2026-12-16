package com.emailawesome.sdk;

import com.emailawesome.sdk.errors.ApiException;
import com.emailawesome.sdk.errors.AuthenticationException;
import com.emailawesome.sdk.errors.BadRequestException;
import com.emailawesome.sdk.errors.DuplicateListUploadException;
import com.emailawesome.sdk.errors.NotFoundException;
import com.emailawesome.sdk.errors.RateLimitedException;
import com.emailawesome.sdk.errors.ServerException;
import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.json.JsonMapper;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Maps a non-2xx response to an {@link ApiException}. The class depends on the status alone; the
 * body is parsed as KnownErrors, then gateway {@code {message}}, then raw text. Everything the
 * exception exposes is redacted.
 *
 * <p>A body the parser cannot decode is treated as plain text, redacted and capped. That includes a
 * body with an over-long number (Jackson's number-length limit, which stays at its default), a
 * body nested deeper than the default nesting depth, and a body with trailing content.
 */
final class ErrorMapper {
  static final ObjectMapper MAPPER =
      new ObjectMapper()
          .setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
          .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

  /**
   * Parses error bodies strictly (trailing text means it is not JSON). Size limits are lifted so a
   * long value or key is still decoded and redacted, not mistaken for plain text; nesting depth
   * keeps its default, and deeper bodies are redacted as plain text.
   */
  private static final ObjectMapper BODY_MAPPER =
      JsonMapper.builder(
              JsonFactory.builder()
                  .streamReadConstraints(
                      StreamReadConstraints.builder()
                          .maxStringLength(Integer.MAX_VALUE)
                          .maxNameLength(Integer.MAX_VALUE)
                          .maxDocumentLength(Long.MAX_VALUE)
                          .build())
                  .build())
          .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
          .build();

  private static final ObjectReader OBJECT_READER =
      MAPPER.readerFor(Map.class).with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

  /**
   * Strictly parses a 2xx body that must be a JSON object. Trailing content, an empty body or a
   * non-object value raise the base ApiException (generic message, no body, no cause).
   */
  static Map<String, Object> readObject(EmailAwesomeClient.RawResponse response) {
    try {
      final Object value = OBJECT_READER.readValue(response.body());
      if (value instanceof Map && !com.emailawesome.sdk.internal.Nesting.tooDeep(value)) {
        @SuppressWarnings("unchecked")
        final Map<String, Object> wire = (Map<String, Object>) value;
        return wire;
      }
    } catch (Exception e) {
      // fall through: never chained, parser messages can echo the body
    }
    throw malformed(response.status());
  }

  static ApiException malformed(int status) {
    return new ApiException(
        "Unexpected response body", status, Collections.<String>emptyList(),
        Collections.<String>emptyList(), null, "");
  }

  private final Redactor redactor;

  private final JsonFactory renderFactory;

  ErrorMapper(Redactor redactor) {
    this(redactor, BODY_MAPPER.getFactory());
  }

  /** Test seam: supplies the factory used to render the redacted tree. */
  ErrorMapper(Redactor redactor, JsonFactory renderFactory) {
    this.redactor = redactor;
    this.renderFactory = renderFactory;
  }

  Redactor redactor() {
    return redactor;
  }

  ApiException map(int status, String rawText, String retryAfterHeader) {
    return map(status, rawText, retryAfterHeader, false, this.redactor);
  }

  /**
   * Maps with a request-specific redactor (extra secret values) and the safe/unsafe flag of the
   * request.
   */
  ApiException map(
      int status,
      String rawText,
      String retryAfterHeader,
      boolean outcomeUnknown,
      Redactor redactor) {
    final String original = rawText == null ? "" : rawText;
    JsonNode parsed = null;
    try {
      final JsonNode candidate = BODY_MAPPER.readTree(original);
      if (candidate != null && !candidate.isMissingNode()) {
        parsed = candidate;
      }
    } catch (Exception e) {
      // not JSON: treated as plain text
    }

    final List<String> codes = new ArrayList<>();
    final List<String> messages = new ArrayList<>();
    String requestId = null;
    JsonNode first = null;
    final String raw;
    String shown = null;
    if (parsed != null) {
      // Decoded JSON: redact every value and key, derive text from the redacted tree, never
      // truncate.
      final JsonNode tree = redactor.redactJson(parsed);
      String rendered;
      try {
        rendered = Redactor.render(tree, renderFactory);
      } catch (Exception e) {
        rendered = "";
      }
      raw = rendered;
      String text = null;
      final JsonNode errors = tree.isObject() ? tree.get("errors") : null;
      if (errors != null && errors.isArray()) {
        for (final JsonNode e : errors) {
          if (!e.isObject()) {
            continue;
          }
          if (first == null) {
            first = e;
          }
          if (e.path("message").isTextual() && !e.get("message").asText().isEmpty()) {
            messages.add(Redactor.cap(e.get("message").asText()));
          }
          if (e.path("code").isTextual()) {
            codes.add(Redactor.cap(e.get("code").asText()));
          }
        }
        if (tree.path("uuid").isTextual()) {
          requestId = Redactor.cap(tree.get("uuid").asText());
        }
        final JsonNode head = errors.size() > 0 ? errors.get(0) : null;
        if (head != null && head.isObject() && head.path("message").isTextual()) {
          text = head.get("message").asText();
        }
      }
      if ((text == null || text.isEmpty())
          && tree.isObject()
          && tree.path("message").isTextual()) {
        text = tree.get("message").asText();
      }
      if (text != null && !text.isEmpty()) {
        shown = Redactor.cap(text);
        if (messages.isEmpty()) {
          messages.add(shown);
        }
      }
    } else {
      raw = Redactor.cap(redactor.redactText(original));
      if (!raw.isEmpty()) {
        shown = raw;
        messages.add(raw);
      }
    }

    final String message = shown == null ? "HTTP " + status : "HTTP " + status + ": " + shown;

    if (status == 400) {
      return new BadRequestException(message, status, codes, messages, requestId, raw);
    }
    if (status == 401 || status == 403) {
      return new AuthenticationException(message, status, codes, messages, requestId, raw);
    }
    if (status == 404) {
      return new NotFoundException(message, status, codes, messages, requestId, raw);
    }
    if (status == 409) {
      final String id = redacted(first, "id");
      final String name = redacted(first, "name");
      final String date = redacted(first, "creation_date");
      final boolean complete = id != null && name != null && date != null;
      return new DuplicateListUploadException(
          message,
          codes,
          messages,
          requestId,
          raw,
          complete ? id : null,
          complete ? name : null,
          complete ? date : null);
    }
    if (status == 429) {
      final Duration retryAfter = RetryPolicy.parseRetryAfter(retryAfterHeader);
      return new RateLimitedException(message, codes, messages, requestId, raw, retryAfter);
    }
    if (status >= 500) {
      return new ServerException(message, status, codes, messages, requestId, raw, outcomeUnknown);
    }
    return new ApiException(message, status, codes, messages, requestId, raw);
  }

  private static String redacted(JsonNode node, String field) {
    if (node == null || !node.path(field).isTextual()) {
      return null;
    }
    return Redactor.cap(node.get(field).asText());
  }
}
