package com.emailawesome.sdk;

import com.emailawesome.sdk.internal.Models;
import com.emailawesome.sdk.internal.Nesting;
import com.emailawesome.sdk.errors.CallbackParseException;
import com.emailawesome.sdk.model.Validation;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectReader;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/** Parses the body of a results callback that the API sends to your endpoint. */
public final class Callbacks {
  @SuppressWarnings("rawtypes")
  private static final ObjectReader READER =
      ErrorMapper.MAPPER
          .readerFor(Map.class)
          .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
          .without(JsonParser.Feature.AUTO_CLOSE_SOURCE);

  private Callbacks() {}

  /**
   * Parses a callback body.
   *
   * @param body the JSON text
   * @return the validation
   * @throws CallbackParseException when the body is not a JSON object or lacks a string
   *     {@code id} or {@code status} (fixed message, no cause)
   */
  public static Validation parse(String body) {
    if (body == null) {
      throw new CallbackParseException();
    }
    return convert(body.getBytes(StandardCharsets.UTF_8));
  }

  /**
   * Parses a callback body.
   *
   * @param body the JSON bytes (UTF-8)
   * @return the validation
   * @throws CallbackParseException when the body is not a JSON object or lacks a string
   *     {@code id} or {@code status} (fixed message, no cause)
   */
  public static Validation parse(byte[] body) {
    if (body == null) {
      throw new CallbackParseException();
    }
    return convert(body);
  }

  /**
   * Parses a callback body. The stream is read to its end and not closed.
   *
   * @param body the JSON stream (UTF-8)
   * @return the validation
   * @throws CallbackParseException when the body cannot be read, is not a JSON object, or lacks a
   *     string {@code id} or {@code status} (fixed message, no cause)
   */
  public static Validation parse(InputStream body) {
    if (body == null) {
      throw new CallbackParseException();
    }
    try {
      return convert(body.readAllBytes());
    } catch (java.io.IOException | RuntimeException e) {
      throw new CallbackParseException();
    }
  }

  /**
   * Parses an already-decoded callback object, for frameworks that have deserialised the body
   * themselves. Returns the same {@link Validation} as {@link #parse(String)}; the argument is
   * deep-copied once (nested maps and lists included) and not retained. Nesting deeper than 100
   * levels (the same rule as a decoded body), which includes self-referencing structures, is
   * rejected.
   *
   * @param body the decoded JSON object
   * @return the validation
   * @throws CallbackParseException when the map is null, has a non-string key at any depth, cannot
   *     be copied (a nested container throws, or nesting exceeds 100 levels), or lacks a string
   *     {@code id} or {@code status} (fixed message, no cause)
   */
  public static Validation parse(Map<String, ?> body) {
    if (body == null) {
      throw new CallbackParseException();
    }
    final Map<String, Object> copy;
    try {
      if (Nesting.tooDeep(body)) {
        throw new CallbackParseException();
      }
      copy = copyMap(body, new java.util.IdentityHashMap<>());
    } catch (RuntimeException e) {
      // Never chained: a failing nested map or a cyclic structure must not leak details.
      throw new CallbackParseException();
    }
    return build(copy);
  }

  /**
   * Copies the (already depth-checked, acyclic) caller structure into maps and lists. A container
   * reached through several references is copied once and the copy reused, so the work is linear in
   * distinct containers; recursion is bounded by the 100-level rule enforced beforehand.
   */
  private static Map<String, Object> copyMap(
      Map<?, ?> source, java.util.IdentityHashMap<Object, Object> memo) {
    final Object known = memo.get(source);
    if (known != null) {
      @SuppressWarnings("unchecked")
      final Map<String, Object> done = (Map<String, Object>) known;
      return done;
    }
    final Map<String, Object> copy = new java.util.LinkedHashMap<>();
    memo.put(source, copy);
    for (final Map.Entry<?, ?> e : source.entrySet()) {
      final Object key = e.getKey();
      if (!(key instanceof String)) {
        throw new CallbackParseException();
      }
      copy.put((String) key, copyValue(e.getValue(), memo));
    }
    return copy;
  }

  private static Object copyValue(Object value, java.util.IdentityHashMap<Object, Object> memo) {
    if (value instanceof Map) {
      return copyMap((Map<?, ?>) value, memo);
    }
    final Iterable<?> items;
    if (value instanceof java.util.Collection) {
      items = (java.util.Collection<?>) value;
    } else if (value instanceof Object[]) {
      items = java.util.Arrays.asList((Object[]) value);
    } else {
      return value;
    }
    final Object known = memo.get(value);
    if (known != null) {
      return known;
    }
    final java.util.List<Object> copy = new java.util.ArrayList<>();
    memo.put(value, copy);
    for (final Object item : items) {
      copy.add(copyValue(item, memo));
    }
    return copy;
  }

  private static Validation build(Map<String, Object> wire) {
    if (!(wire.get("id") instanceof String) || !(wire.get("status") instanceof String)) {
      throw new CallbackParseException();
    }
    return Models.validation(wire);
  }

  private static boolean startsWithBom(byte[] b, int at) {
    return b.length >= at + 3
        && b[at] == (byte) 0xEF
        && b[at + 1] == (byte) 0xBB
        && b[at + 2] == (byte) 0xBF;
  }

  @SuppressWarnings("unchecked")
  private static Validation convert(byte[] bytes) {
    try {
      final int skip = startsWithBom(bytes, 0) ? 3 : 0;
      // Jackson would silently skip a second BOM; only one is allowed.
      if (skip == 3 && startsWithBom(bytes, 3)) {
        throw new CallbackParseException();
      }
      final Object value = READER.readValue(bytes, skip, bytes.length - skip);
      if (!(value instanceof Map) || Nesting.tooDeep(value)) {
        throw new CallbackParseException();
      }
      return build((Map<String, Object>) value);
    } catch (CallbackParseException e) {
      throw e;
    } catch (Exception e) {
      // Never chained or quoted: parser messages can echo the body.
      throw new CallbackParseException();
    }
  }
}
