package com.emailawesome.sdk.ci;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import com.fasterxml.jackson.dataformat.yaml.YAMLParser;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** Reads the {@code uses} keys of GitHub workflow files for the pin guard, with a real YAML parser. */
final class WorkflowPins {

  private static final Pattern VALUE = Pattern.compile("([\\w.-]+/[\\w./-]+)@(\\S+)");
  private static final Pattern SHA = Pattern.compile("[0-9a-f]{40}");

  /** One {@code uses} value that was read. */
  static final class Use {
    final String action;
    final String ref;
    final String version;

    Use(final String action, final String ref, final String version) {
      this.action = action;
      this.ref = ref;
      this.version = version;
    }
  }

  /** Every readable use, and a message for each one that is unreadable or not pinned. */
  static final class Parsed {
    final List<Use> uses = new ArrayList<>();
    final List<String> problems = new ArrayList<>();
  }

  private WorkflowPins() {}

  /** A scalar of the parsed tree with where it was read. */
  private static final class Scalar {
    final JsonToken token;
    final String text;
    final int line;
    final int column;

    Scalar(final JsonToken token, final String text, final int line, final int column) {
      this.token = token;
      this.text = text;
      this.line = line;
      this.column = column;
    }
  }

  /**
   * Parses the workflow as YAML and checks every {@code jobs.*.uses} and {@code jobs.*.steps[].uses}. Anything
   * that cannot be read is a problem, never skipped: invalid YAML, several documents, anchors, aliases, merge
   * keys, duplicate keys, a non-string {@code uses}, or a {@code jobs}/{@code steps} that is not a map/list.
   */
  static Parsed parse(final String text) {
    final Parsed out = new Parsed();
    final String[] lines = text.split("\\R", -1);
    try (JsonParser p = new YAMLFactory().createParser(text)) {
      p.enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION);
      final Object root = read(p, next(p));
      if (p.nextToken() != null) {
        out.problems.add("more than one YAML document");
        return out;
      }
      walk(root, lines, out);
    } catch (IOException | RuntimeException e) {
      out.problems.add("not valid YAML: " + e.getMessage());
    }
    return out;
  }

  /** Next token; anchors, aliases and a missing token are errors (fail closed). */
  private static JsonToken next(final JsonParser p) throws IOException {
    final JsonToken t = p.nextToken();
    if (t == null) {
      throw new IOException("empty document");
    }
    if (p.getObjectId() != null || ((YAMLParser) p).isCurrentAlias()) {
      throw new IOException("YAML anchors and aliases are not allowed (line " + p.currentTokenLocation().getLineNr() + ")");
    }
    return t;
  }

  private static Object read(final JsonParser p, final JsonToken t) throws IOException {
    if (t == JsonToken.START_OBJECT) {
      final Map<String, Object> map = new LinkedHashMap<>();
      for (JsonToken k = next(p); k != JsonToken.END_OBJECT; k = next(p)) {
        final String key = p.currentName();
        if (key.equals("<<")) {
          throw new IOException("YAML merge keys are not allowed (line " + p.currentTokenLocation().getLineNr() + ")");
        }
        map.put(key, read(p, next(p)));
      }
      return map;
    }
    if (t == JsonToken.START_ARRAY) {
      final List<Object> list = new ArrayList<>();
      for (JsonToken v = next(p); v != JsonToken.END_ARRAY; v = next(p)) {
        list.add(read(p, v));
      }
      return list;
    }
    return new Scalar(t, p.getText(), p.currentTokenLocation().getLineNr(), p.currentTokenLocation().getColumnNr());
  }

  private static void walk(final Object root, final String[] lines, final Parsed out) {
    if (!(root instanceof Map)) {
      out.problems.add("the workflow is not a YAML mapping");
      return;
    }
    final Object jobs = ((Map<?, ?>) root).get("jobs");
    if (jobs == null) {
      return;
    }
    if (!(jobs instanceof Map)) {
      out.problems.add("jobs is not a mapping");
      return;
    }
    for (final Map.Entry<?, ?> job : ((Map<?, ?>) jobs).entrySet()) {
      if (!(job.getValue() instanceof Map)) {
        out.problems.add("job " + job.getKey() + " is not a mapping");
        continue;
      }
      final Map<?, ?> j = (Map<?, ?>) job.getValue();
      if (j.containsKey("uses")) {
        checkUse(j.get("uses"), lines, out);
      }
      final Object steps = j.get("steps");
      if (steps == null) {
        continue;
      }
      if (!(steps instanceof List)) {
        out.problems.add("steps of job " + job.getKey() + " is not a list");
        continue;
      }
      for (final Object step : (List<?>) steps) {
        if (!(step instanceof Map)) {
          out.problems.add("a step of job " + job.getKey() + " is not a mapping");
        } else if (((Map<?, ?>) step).containsKey("uses")) {
          checkUse(((Map<?, ?>) step).get("uses"), lines, out);
        }
      }
    }
  }

  private static void checkUse(final Object node, final String[] lines, final Parsed out) {
    if (!(node instanceof Scalar) || ((Scalar) node).token != JsonToken.VALUE_STRING) {
      out.problems.add("uses is not a string value");
      return;
    }
    final Scalar s = (Scalar) node;
    final String line = s.line >= 1 && s.line <= lines.length ? lines[s.line - 1] : "";
    final String shown = line.strip();
    final Matcher m = VALUE.matcher(s.text);
    if (!m.matches()) {
      out.problems.add("unreadable uses value '" + s.text + "' in: " + shown);
      return;
    }
    final String rest = s.column >= 1 && s.column - 1 <= line.length() ? line.substring(s.column - 1) : "";
    final int hash = commentStart(rest);
    final String version = hash < 0 ? null : firstToken(rest.substring(hash + 1));
    out.uses.add(new Use(m.group(1), m.group(2), version));
    if (!SHA.matcher(m.group(2)).matches() || version == null) {
      out.problems.add("not a full SHA with a version comment: " + shown);
    }
  }

  /** Index of the closing quote of the quote opened at {@code open}, or the line length. */
  private static int closingQuote(final String s, final int open) {
    final char q = s.charAt(open);
    int i = open + 1;
    while (i < s.length()) {
      final char c = s.charAt(i);
      if (q == '"' && c == '\\') {
        i += 2;
        continue;
      }
      if (c == q) {
        if (q == '\'' && i + 1 < s.length() && s.charAt(i + 1) == '\'') {
          i += 2;
          continue;
        }
        return i;
      }
      i++;
    }
    return s.length();
  }

  /** Index of a {@code #} that starts a comment (outside quotes, at the start or after a space). */
  private static int commentStart(final String line) {
    int i = 0;
    while (i < line.length()) {
      final char c = line.charAt(i);
      if (c == '"' || c == '\'') {
        i = closingQuote(line, i) + 1;
        continue;
      }
      if (c == '#' && (i == 0 || line.charAt(i - 1) == ' ' || line.charAt(i - 1) == '\t')) {
        return i;
      }
      i++;
    }
    return -1;
  }

  private static String firstToken(final String comment) {
    final String t = comment.strip();
    if (t.isEmpty()) {
      return null;
    }
    final int sp = t.indexOf(' ');
    return sp < 0 ? t : t.substring(0, sp);
  }

  static List<Path> files(final Path dir) throws IOException {
    try (Stream<Path> s = Files.list(dir)) {
      return s.filter(f -> f.toString().endsWith(".yml") || f.toString().endsWith(".yaml")).sorted().collect(Collectors.toList());
    }
  }
}
