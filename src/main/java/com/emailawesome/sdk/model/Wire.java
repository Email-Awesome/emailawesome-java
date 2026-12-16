package com.emailawesome.sdk.model;

import java.util.List;
import java.util.Map;

/** Type checks for decoded wire objects. A violation throws IllegalArgumentException (no data). */
final class Wire {
  private Wire() {}

  static IllegalArgumentException bad() {
    return new IllegalArgumentException("Malformed wire value");
  }

  /** A present, non-null value must be a string. */
  static void optString(Map<String, Object> m, String key) {
    final Object v = m.get(key);
    if (v != null && !(v instanceof String)) {
      throw bad();
    }
  }

  /** A present, non-null value must be an object. */
  static void optObject(Map<String, Object> m, String key) {
    final Object v = m.get(key);
    if (v != null && !(v instanceof Map)) {
      throw bad();
    }
  }

  /** A present, non-null value must be a list; null or absent is an empty list. */
  static List<?> optList(Map<String, Object> m, String key) {
    final Object v = m.get(key);
    if (v == null) {
      return java.util.Collections.emptyList();
    }
    if (!(v instanceof List)) {
      throw bad();
    }
    return (List<?>) v;
  }

  /** A present, non-null value must be an integer that fits in [min, max]; returns it exactly. */
  static Long optInteger(Object v, long min, long max) {
    return v == null ? null : Long.valueOf(integer(v, min, max));
  }

  static long integer(Object v, long min, long max) {
    final java.math.BigDecimal d;
    if (v instanceof Integer || v instanceof Long || v instanceof Short || v instanceof Byte) {
      d = java.math.BigDecimal.valueOf(((Number) v).longValue());
    } else if (v instanceof java.math.BigInteger) {
      d = new java.math.BigDecimal((java.math.BigInteger) v);
    } else if (v instanceof java.math.BigDecimal) {
      d = (java.math.BigDecimal) v;
    } else if (v instanceof Double || v instanceof Float) {
      final double x = ((Number) v).doubleValue();
      if (Double.isNaN(x) || Double.isInfinite(x)) {
        throw bad();
      }
      d = new java.math.BigDecimal(x);
    } else {
      throw bad();
    }
    if (d.signum() == 0) {
      // Zero with any exponent (0E+20); BigDecimal gives every zero precision 1.
      return 0L;
    }
    // Judged by value, not spelling: 10, 10.0 and 1e1 are the same integer.
    if (d.precision() - d.scale() > 20) {
      throw bad();
    }
    final java.math.BigInteger exact;
    try {
      exact = d.toBigIntegerExact();
    } catch (ArithmeticException e) {
      throw bad();
    }
    if (exact.bitLength() > 63) {
      throw bad();
    }
    final long l = exact.longValue();
    if (l < min || l > max) {
      throw bad();
    }
    return l;
  }

  /** A Validation needs a string id and status. */
  static void validation(Object v) {
    if (!(v instanceof Map)) {
      throw bad();
    }
    final Map<?, ?> m = (Map<?, ?>) v;
    if (!(m.get("id") instanceof String) || !(m.get("status") instanceof String)) {
      throw bad();
    }
  }
}
