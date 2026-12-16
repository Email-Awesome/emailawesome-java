package com.emailawesome.sdk;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonGenerator;
import java.io.IOException;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Deque;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.LongAdder;

/**
 * Replaces email addresses with {@code [EMAIL]} and secrets (the API key, callback header values)
 * with {@code [REDACTED]}, following the shared "email token rule" (token-v1).
 *
 * <p>Hand-written single pass, no regular expressions on untrusted text: decode {@code \}{@code
 * uXXXX} escapes once, NFC-normalise, split into tokens on a fixed separator set, treat a token
 * containing an at-sign form or {@code %40} as an email token (with a bounded 16-token look-back
 * for quoted local parts), merge spans, then replace the secrets. Over-redaction is accepted.
 */
final class Redactor {
  /** Longest plain-text or message string kept; anything beyond is dropped after redaction. */
  static final int MAX_INSPECTED_CHARS = 64 * 1024;

  /** Test hook: incremented once per character visited in every pass (linearity evidence). */
  static final LongAdder OPS = new LongAdder();

  private static volatile boolean opsEnabled;

  /** Test hook: turns the OPS counter on or off (off by default, no counting on the hot path). */
  static void setOpsEnabled(boolean on) {
    opsEnabled = on;
  }

  private static void ops(long n) {
    if (opsEnabled) {
      OPS.add(n);
    }
  }

  private static final int MIN_SECRET_LENGTH = 4;
  private static final int MAX_LOOK_BACK = 16;
  private static final String EMAIL = "[EMAIL]";
  private static final String REDACTED = "[REDACTED]";
  private static final String LEADING_KEPT = "([{<'";
  private static final String TRAILING_KEPT = ".,;:!?)]}>'";

  private final String apiKey;
  private final List<String> secrets;
  private final Forms forms;

  Redactor(String apiKey) {
    this(
        apiKey == null || apiKey.isEmpty() ? null : apiKey,
        apiKey == null || apiKey.isEmpty()
            ? Collections.<String>emptyList()
            : Collections.singletonList(apiKey));
  }

  private Redactor(String apiKey, List<String> secrets) {
    this.apiKey = apiKey;
    this.secrets = secrets;
    this.forms = Forms.build(secrets, apiKey);
  }

  /** A redactor that also replaces each of the given (non-null) values with {@code [REDACTED]}. */
  Redactor withSecrets(Collection<String> values) {
    final List<String> all = new ArrayList<>(secrets);
    for (final String v : values) {
      if (v != null && !v.isEmpty()) {
        all.add(v);
      }
    }
    return new Redactor(apiKey, all);
  }

  /** The secret values this redactor replaces. */
  List<String> secrets() {
    return Collections.unmodifiableList(secrets);
  }

  /**
   * Caps a redacted string at {@link #MAX_INSPECTED_CHARS} UTF-16 code units, never splitting a
   * surrogate pair (a pair straddling the limit is dropped whole).
   */
  static String cap(String s) {
    if (s == null || s.length() <= MAX_INSPECTED_CHARS) {
      return s;
    }
    int end = MAX_INSPECTED_CHARS;
    if (Character.isHighSurrogate(s.charAt(end - 1)) && Character.isLowSurrogate(s.charAt(end))) {
      end--;
    }
    return s.substring(0, end);
  }

  // ---- JSON ----

  /** As {@link #redactJson(JsonNode, List)}, with this redactor's precomputed secret forms. */
  JsonNode redactJson(JsonNode node) {
    return redactJson(node, forms);
  }

  /** A new tree in which every string value and object key has been through {@link #redactText}. */
  static JsonNode redactJson(JsonNode node, List<String> secrets) {
    return redactJson(node, Forms.build(secrets, null));
  }

  private static JsonNode scalar(JsonNode node, Forms forms) {
    if (node.isTextual()) {
      return JsonNodeFactory.instance.textNode(redactText(node.asText(), forms));
    }
    return node.deepCopy();
  }

  /**
   * One container being walked: the iterator over its source children and, when copying, its output
   * node. The same type serves {@link #redactJson} (copying) and {@link #render} (output nodes
   * unused).
   */
  private static final class Frame {
    final ObjectNode outObject;
    final ArrayNode outArray;
    final Iterator<Map.Entry<String, JsonNode>> fields;
    final Iterator<JsonNode> elements;

    Frame(JsonNode src) {
      this(src, true);
    }

    Frame(JsonNode src, boolean copy) {
      if (src.isObject()) {
        outObject = copy ? JsonNodeFactory.instance.objectNode() : null;
        outArray = null;
        fields = src.fields();
        elements = null;
      } else {
        outObject = null;
        outArray = copy ? JsonNodeFactory.instance.arrayNode() : null;
        fields = null;
        elements = src.elements();
      }
    }

    boolean isObject() {
      return fields != null;
    }

    JsonNode out() {
      return outObject != null ? outObject : outArray;
    }

    boolean hasNext() {
      return fields != null ? fields.hasNext() : elements.hasNext();
    }
  }

  private static boolean isContainer(JsonNode n) {
    return n.isObject() || n.isArray();
  }

  /** Iterative (explicit stack) copy, so nesting depth cannot overflow the call stack. */
  private static JsonNode redactJson(JsonNode root, Forms forms) {
    if (root == null) {
      return null;
    }
    if (!isContainer(root)) {
      return scalar(root, forms);
    }
    final Deque<Frame> stack = new ArrayDeque<>();
    final Frame top0 = new Frame(root);
    stack.push(top0);
    while (!stack.isEmpty()) {
      final Frame top = stack.peek();
      if (!top.hasNext()) {
        stack.pop();
        continue;
      }
      final String key;
      final JsonNode child;
      if (top.fields != null) {
        final Map.Entry<String, JsonNode> e = top.fields.next();
        key = redactText(e.getKey(), forms);
        child = e.getValue();
      } else {
        key = null;
        child = top.elements.next();
      }
      final JsonNode placed;
      if (isContainer(child)) {
        final Frame f = new Frame(child);
        stack.push(f);
        placed = f.out();
      } else {
        placed = scalar(child, forms);
      }
      if (top.outObject != null) {
        top.outObject.set(key, placed);
      } else {
        top.outArray.add(placed);
      }
    }
    return top0.out();
  }

  /**
   * Compact JSON text of a tree, written iteratively (the mapper's own writer recurses per level).
   */
  static String render(JsonNode root, JsonFactory factory) throws IOException {
    final StringWriter w = new StringWriter();
    try (JsonGenerator g = factory.createGenerator(w)) {
      if (!isContainer(root)) {
        g.writeTree(root);
      } else {
        final Deque<Frame> stack = new ArrayDeque<>();
        open(g, root, stack);
        while (!stack.isEmpty()) {
          final Frame top = stack.peek();
          if (!top.hasNext()) {
            stack.pop();
            if (top.isObject()) {
              g.writeEndObject();
            } else {
              g.writeEndArray();
            }
            continue;
          }
          final JsonNode child;
          if (top.isObject()) {
            final Map.Entry<String, JsonNode> e = top.fields.next();
            g.writeFieldName(e.getKey());
            child = e.getValue();
          } else {
            child = top.elements.next();
          }
          if (isContainer(child)) {
            open(g, child, stack);
          } else {
            g.writeTree(child);
          }
        }
      }
    }
    return w.toString();
  }

  private static void open(JsonGenerator g, JsonNode node, Deque<Frame> stack)
      throws IOException {
    if (node.isObject()) {
      g.writeStartObject();
    } else {
      g.writeStartArray();
    }
    stack.push(new Frame(node, false));
  }

  // ---- text ----

  String redactText(String text) {
    return redactText(text, forms);
  }

  static String redactText(String text, List<String> secrets) {
    return redactText(text, Forms.build(secrets, null));
  }

  private static String redactText(String text, Forms forms) {
    if (text == null) {
      return null;
    }
    final String normalised = normalise(decode(text));
    return replaceSecrets(redactEmails(normalised), forms);
  }

  private static int hex(char c) {
    if (c >= '0' && c <= '9') {
      return c - '0';
    }
    if (c >= 'a' && c <= 'f') {
      return c - 'a' + 10;
    }
    if (c >= 'A' && c <= 'F') {
      return c - 'A' + 10;
    }
    return -1;
  }

  /** The code unit of a {@code \}{@code uXXXX} escape starting at {@code i}, or -1. */
  private static int escapeAt(String s, int i) {
    if (i + 6 > s.length()) {
      return -1;
    }
    if (s.charAt(i) != '\\' || s.charAt(i + 1) != 'u') {
      return -1;
    }
    int v = 0;
    for (int k = 2; k < 6; k++) {
      final int d = hex(s.charAt(i + k));
      if (d < 0) {
        return -1;
      }
      v = (v << 4) | d;
    }
    return v;
  }

  private static String decode(String s) {
    if (s.indexOf('\\') < 0) {
      ops(s.length());
      return s;
    }
    final int n = s.length();
    final StringBuilder out = new StringBuilder(n);
    int i = 0;
    while (i < n) {
      ops(1);
      final char c = s.charAt(i);
      if (c != '\\') {
        out.append(c);
        i++;
        continue;
      }
      final int v = escapeAt(s, i);
      if (v < 0) {
        out.append(c);
        i++;
      } else if (Character.isHighSurrogate((char) v)) {
        final int low = escapeAt(s, i + 6);
        if (low >= 0 && Character.isLowSurrogate((char) low)) {
          out.append((char) v).append((char) low);
          ops(11);
          i += 12;
        } else {
          out.append(c); // lone surrogate escape stays literal
          i++;
        }
      } else if (Character.isLowSurrogate((char) v)) {
        out.append(c);
        i++;
      } else {
        out.append((char) v);
        ops(5);
        i += 6;
      }
    }
    return out.toString();
  }

  private static String normalise(String s) {
    ops(s.length());
    return Normalizer.normalize(s, Normalizer.Form.NFC);
  }

  static boolean isSeparator(char c) {
    return (c >= 0x09 && c <= 0x0D)
        || c == 0x20
        || c == 0x85
        || c == 0xA0
        || c == 0x1680
        || (c >= 0x2000 && c <= 0x200A)
        || c == 0x2028
        || c == 0x2029
        || c == 0x202F
        || c == 0x205F
        || c == 0x3000;
  }

  private static boolean isEmailToken(String s, int from, int to) {
    for (int i = from; i < to; i++) {
      final char c = s.charAt(i);
      if (c == '@' || c == '＠' || c == '﹫') {
        return true;
      }
      if (c == '%' && i + 2 < to && s.charAt(i + 1) == '4' && s.charAt(i + 2) == '0') {
        return true;
      }
    }
    return false;
  }

  /** The text with every email-like span replaced by the email placeholder. */
  private static String redactEmails(String s) {
    final int n = s.length();
    // Tokenise.
    final List<int[]> tokens = new ArrayList<>();
    int i = 0;
    while (i < n) {
      ops(1);
      if (isSeparator(s.charAt(i))) {
        i++;
        continue;
      }
      final int start = i;
      while (i < n && !isSeparator(s.charAt(i))) {
        ops(1);
        i++;
      }
      tokens.add(new int[] {start, i});
    }

    // Spans as token index ranges [first, last], merged only when they overlap.
    final List<int[]> spans = new ArrayList<>();
    for (int t = 0; t < tokens.size(); t++) {
      final int[] tok = tokens.get(t);
      ops(tok[1] - tok[0]);
      if (!isEmailToken(s, tok[0], tok[1])) {
        continue;
      }
      int first = t;
      final int p = quoteAtIndex(s, tok[0], tok[1]);
      if (p >= 0) {
        final int limit = Math.max(0, t - MAX_LOOK_BACK);
        for (int b = t - 1; b >= limit; b--) {
          ops(1);
          if (s.charAt(tokens.get(b)[0]) == '"') {
            first = b;
            break;
          }
        }
      }
      // A look-back may reach into earlier spans; absorb every span it overlaps.
      while (!spans.isEmpty() && spans.get(spans.size() - 1)[1] >= first) {
        first = Math.min(first, spans.remove(spans.size() - 1)[0]);
      }
      spans.add(new int[] {first, t});
    }
    if (spans.isEmpty()) {
      return s;
    }

    final StringBuilder out = new StringBuilder(n);
    int pos = 0;
    for (final int[] span : spans) {
      int from = tokens.get(span[0])[0];
      int to = tokens.get(span[1])[1];
      ops(to - from);
      while (from < to && LEADING_KEPT.indexOf(s.charAt(from)) >= 0) {
        from++;
      }
      int tail = to;
      while (tail > from && TRAILING_KEPT.indexOf(s.charAt(tail - 1)) >= 0) {
        tail--;
      }
      out.append(s, pos, from);
      out.append(EMAIL).append(s, tail, to);
      pos = to;
    }
    out.append(s, pos, n);
    return out.toString();
  }

  /** Index of the first {@code "@} when no other quote precedes it in the token, else -1. */
  private static int quoteAtIndex(String s, int from, int to) {
    for (int i = from; i < to; i++) {
      if (s.charAt(i) == '"') {
        return i + 1 < to && s.charAt(i + 1) == '@' ? i : -1;
      }
    }
    return -1;
  }

  /**
   * The JSON string-literal escaping of {@code v} (no surrounding quotes), matching JavaScript's
   * {@code JSON.stringify(v).slice(1, -1)}: quote and backslash escaped, short escapes for {@code
   * \b \f \n \r \t}, other C0 controls as lowercase {@code \}{@code u00xx}, a lone surrogate
   * as lowercase {@code \}{@code udxxx}, and a valid surrogate pair copied unchanged.
   */
  private static String jsonEscape(String v) {
    final StringBuilder b = new StringBuilder(v.length() + 8);
    for (int i = 0; i < v.length(); i++) {
      final char c = v.charAt(i);
      switch (c) {
        case '"':
          b.append("\\\"");
          break;
        case '\\':
          b.append("\\\\");
          break;
        case '\b':
          b.append("\\b");
          break;
        case '\f':
          b.append("\\f");
          break;
        case '\n':
          b.append("\\n");
          break;
        case '\r':
          b.append("\\r");
          break;
        case '\t':
          b.append("\\t");
          break;
        default:
          if (c < 0x20) {
            b.append("\\u00")
                .append(Character.forDigit(c >> 4, 16))
                .append(Character.forDigit(c & 15, 16));
          } else if (Character.isHighSurrogate(c)
              && i + 1 < v.length()
              && Character.isLowSurrogate(v.charAt(i + 1))) {
            b.append(c).append(v.charAt(i + 1));
            i++;
          } else if (Character.isSurrogate(c)) {
            b.append("\\u").append(Integer.toHexString(c));
          } else {
            b.append(c);
          }
      }
    }
    return b.toString();
  }

  /**
   * Lower-cases per code point, keeping every index aligned: a code point whose lower-case form
   * does not have the same UTF-16 length as the code point itself is left unchanged. The Node and
   * Python SDKs follow the same rule, so all three agree on which text matches a secret.
   */
  static String fold(String s) {
    final int n = s.length();
    StringBuilder out = null;
    int i = 0;
    while (i < n) {
      final int cp = s.codePointAt(i);
      final int len = Character.charCount(cp);
      String lower = null;
      if (cp < 0x80) {
        if (cp >= 'A' && cp <= 'Z') {
          lower = String.valueOf((char) (cp + 32));
        }
      } else {
        // U+0130 is the only code point whose full lower-case mapping has another length; the
        // simple mapping of Character.toLowerCase would turn it into "i", so keep it unchanged.
        final int lowerCp = cp == 0x130 ? cp : Character.toLowerCase(cp);
        if (lowerCp != cp && Character.charCount(lowerCp) == len) {
          lower = new String(Character.toChars(lowerCp));
        }
      }
      if (lower != null) {
        if (out == null) {
          out = new StringBuilder(n).append(s, 0, i);
        }
        out.append(lower);
      } else if (out != null) {
        out.append(s, i, i + len);
      }
      i += len;
    }
    ops(n);
    return out == null ? s : out.toString();
  }

  private static boolean isUnreserved(int c) {
    return (c >= 'A' && c <= 'Z')
        || (c >= 'a' && c <= 'z')
        || (c >= '0' && c <= '9')
        || "-_.!~*'()".indexOf(c) >= 0;
  }

  /** JavaScript's encodeURIComponent: unreserved set as is, everything else UTF-8 {@code %XX}. */
  static String encodeUriComponent(String v) {
    final StringBuilder b = new StringBuilder(v.length() + 16);
    int i = 0;
    while (i < v.length()) {
      final int cp = v.codePointAt(i);
      final int len = Character.charCount(cp);
      if (cp < 0x80 && isUnreserved(cp)) {
        b.append((char) cp);
      } else {
        for (final byte x : v.substring(i, i + len).getBytes(StandardCharsets.UTF_8)) {
          b.append('%')
              .append(Character.toUpperCase(Character.forDigit((x >> 4) & 15, 16)))
              .append(Character.toUpperCase(Character.forDigit(x & 15, 16)));
        }
      }
      i += len;
    }
    return b.toString();
  }

  /** The case-folded secret forms to match, longest first, built once per redactor. */
  private static final class Forms {
    final String[] active;

    private Forms(String[] active) {
      this.active = active;
    }

    static Forms build(List<String> secrets, String apiKey) {
      final Set<String> all = new LinkedHashSet<>();
      for (final String v : secrets) {
        if (v == null) {
          continue;
        }
        all.add(v);
        all.add(normalise(decode(v)));
        all.add(normalise(decode(jsonEscape(v))));
        if (v.equals(apiKey)) {
          all.add(encodeUriComponent(v));
        }
      }
      final Set<String> folded = new LinkedHashSet<>();
      for (final String form : all) {
        if (form.codePointCount(0, form.length()) >= MIN_SECRET_LENGTH) {
          folded.add(fold(form));
        }
      }
      final List<String> list = new ArrayList<>(folded);
      list.sort((a, b) -> b.length() - a.length());
      return new Forms(list.toArray(new String[0]));
    }
  }

  /** Start of the next literal {@code [EMAIL]}/{@code [REDACTED]} at or after {@code from}. */
  private static int nextPlaceholder(String s, int from, int[] endOut) {
    int i = s.indexOf('[', from);
    while (i >= 0) {
      if (s.startsWith(EMAIL, i)) {
        endOut[0] = i + EMAIL.length();
        return i;
      }
      if (s.startsWith(REDACTED, i)) {
        endOut[0] = i + REDACTED.length();
        return i;
      }
      i = s.indexOf('[', i + 1);
    }
    return -1;
  }

  /**
   * Every match span of every form is computed; spans overlapping by at least one character merge
   * into one {@code [REDACTED]} (touching spans stay separate). Placeholders, inserted or already
   * literally present, are never matched inside or into.
   *
   * <p>Cost: the text is scanned once and, at each position, every active form is tried, so the
   * work is O(n * sum of the form lengths) in the worst case (n is the text length), plus the
   * one-off fold and sort of the forms.
   */
  private static String replaceSecrets(String s, Forms forms) {
    final String[] active = forms.active;
    if (active.length == 0) {
      return s;
    }
    final String f = fold(s);
    final int n = s.length();
    final StringBuilder out = new StringBuilder(n);
    final int[] holderEnd = new int[1];
    int holderStart = nextPlaceholder(s, 0, holderEnd);
    int pos = 0;
    int spanStart = -1;
    int spanEnd = -1;
    int i = 0;
    while (i < n) {
      ops(1);
      if (spanStart >= 0 && i >= spanEnd) {
        out.append(s, pos, spanStart).append(REDACTED);
        pos = spanEnd;
        spanStart = -1;
      }
      if (holderStart >= 0 && i == holderStart) {
        ops(holderEnd[0] - i - 1);
        i = holderEnd[0];
        holderStart = nextPlaceholder(s, i, holderEnd);
        continue;
      }
      final int limit = holderStart >= 0 ? holderStart : n;
      int best = 0;
      for (final String secret : active) {
        final int len = secret.length();
        if (len > best && i + len <= limit && f.startsWith(secret, i)) {
          best = len;
        }
      }
      if (best > 0) {
        ops(best);
        if (spanStart < 0) {
          spanStart = i;
          spanEnd = i + best;
        } else {
          spanEnd = Math.max(spanEnd, i + best);
        }
      }
      i++;
    }
    if (spanStart >= 0) {
      out.append(s, pos, spanStart).append(REDACTED);
      pos = spanEnd;
    }
    out.append(s, pos, n);
    return out.toString();
  }
}
