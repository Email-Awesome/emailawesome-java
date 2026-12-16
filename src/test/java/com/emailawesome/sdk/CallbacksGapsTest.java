package com.emailawesome.sdk;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.emailawesome.sdk.StubServer.Reply;
import com.emailawesome.sdk.errors.ApiException;
import com.emailawesome.sdk.errors.CallbackParseException;
import com.emailawesome.sdk.model.Validation;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.AbstractList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Nesting rule: a 2xx or callback body
 * nested deeper than 100 levels (objects and arrays together; the top-level object is level 1; an
 * empty innermost container counts; scalars add nothing) is malformed; depth 100 is accepted.
 * Plus the parsed-object overload: MAX_DEPTH, self-reference, and failures inside java.util.List.
 */
class CallbacksGapsTest {

  private static String repeat(String s, int n) {
    final StringBuilder sb = new StringBuilder();
    for (int i = 0; i < n; i++) {
      sb.append(s);
    }
    return sb.toString();
  }

  /** {@code containers} nested containers, with the given innermost shape. */
  private static String nest(int containers, String bottom) {
    switch (bottom) {
      case "scalar":
        return repeat("[", containers) + "1" + repeat("]", containers);
      case "empty-array":
        return repeat("[", containers - 1) + "[]" + repeat("]", containers - 1);
      case "empty-object":
        return repeat("[", containers - 1) + "{}" + repeat("]", containers - 1);
      default:
        return repeat("{\"k\":", containers - 1) + "{}" + repeat("}", containers - 1);
    }
  }

  private static final String[] BOTTOMS = {"scalar", "empty-array", "empty-object", "object-chain"};

  /** Adds {@code "n":<nested>} to the last top-level brace of a valid body. */
  private static String withNested(String valid, String nested) {
    final int end = valid.lastIndexOf('}');
    return valid.substring(0, end) + ",\"n\":" + nested + "}";
  }

  // --- HTTP paths ---

  private StubServer server;
  private EmailAwesomeClient client;

  @BeforeEach
  void setUp() {
    server = new StubServer();
    client =
        EmailAwesomeClient.builder()
            .apiKey("ea_test_key_123")
            .baseUrl(server.baseUrl())
            .sleeper(d -> {})
            .jitter(() -> 0)
            .build();
  }

  @AfterEach
  void tearDown() {
    client.close();
    server.close();
  }

  static Stream<Arguments> httpCases() {
    final List<Arguments> out = new ArrayList<>();
    for (final MalformedBodyTest.Op op : MalformedBodyTest.Op.values()) {
      for (final String bottom : BOTTOMS) {
        // top-level object is level 1; nest(k) adds k containers below it
        out.add(Arguments.of(op, bottom, 99, false));
        out.add(Arguments.of(op, bottom, 100, true));
      }
    }
    return out.stream();
  }

  @ParameterizedTest(name = "{0} {1} below={2}")
  @MethodSource("httpCases")
  void aTwoXxBodyNestedDeeperThan100IsMalformedAndDepth100IsAccepted(
      MalformedBodyTest.Op op, String bottom, int below, boolean reject) {
    // the tests below the top object: level = 1 + below
    server.enqueue(Reply.json(op.status, withNested(op.valid, nest(below, bottom))));
    if (!reject) {
      assertThatCode(() -> op.call.accept(client)).doesNotThrowAnyException();
      return;
    }
    assertThatThrownBy(() -> op.call.accept(client))
        .isExactlyInstanceOf(ApiException.class)
        .satisfies(
            t -> {
              final ApiException e = (ApiException) t;
              assertThat(e.httpStatus()).isEqualTo(op.status);
              assertThat(e.codes()).isEmpty();
              assertThat(e.messages()).isEmpty();
              assertThat(e.rawBody()).isEmpty();
              assertThat(e.getCause()).isNull();
            });
  }

  // --- Callbacks.parse(String | byte[] | InputStream) ---

  private static final String VALID = "{\"id\":\"v-1\",\"status\":\"COMPLETE\"}";

  @ParameterizedTest
  @MethodSource("bottoms")
  void callbackBodiesDeeperThan100AreRejectedWithTheFixedError(String bottom) {
    final String ok = withNested(VALID, nest(99, bottom));
    final String bad = withNested(VALID, nest(100, bottom));
    assertThat(Callbacks.parse(ok).getId()).isEqualTo("v-1");
    assertThat(Callbacks.parse(ok.getBytes(StandardCharsets.UTF_8)).getId()).isEqualTo("v-1");
    assertThat(
            Callbacks.parse(new ByteArrayInputStream(ok.getBytes(StandardCharsets.UTF_8)))
                .getId())
        .isEqualTo("v-1");
    assertThatThrownBy(() -> Callbacks.parse(bad))
        .isInstanceOf(CallbackParseException.class)
        .hasMessage("Malformed callback body")
        .hasNoCause();
    assertThatThrownBy(() -> Callbacks.parse(bad.getBytes(StandardCharsets.UTF_8)))
        .isInstanceOf(CallbackParseException.class)
        .hasNoCause();
    assertThatThrownBy(
            () -> Callbacks.parse(new ByteArrayInputStream(bad.getBytes(StandardCharsets.UTF_8))))
        .isInstanceOf(CallbackParseException.class)
        .hasNoCause();
  }

  static Stream<String> bottoms() {
    return Stream.of(BOTTOMS);
  }

  // --- Callbacks.parse(Map) ---

  private static Map<String, Object> valid() {
    final Map<String, Object> m = new LinkedHashMap<>();
    m.put("id", "v-1");
    m.put("status", "COMPLETE");
    return m;
  }

  private static void assertFixed(Map<String, ?> body) {
    assertThatThrownBy(() -> Callbacks.parse(body))
        .isInstanceOf(CallbackParseException.class)
        .hasMessage("Malformed callback body")
        .hasNoCause();
  }

  /** A map nested {@code containers} levels in total (top included), through maps only. */
  private static Map<String, Object> mapChain(int containers) {
    final Map<String, Object> top = valid();
    Map<String, Object> cur = top;
    for (int i = 1; i < containers; i++) {
      final Map<String, Object> next = new LinkedHashMap<>();
      cur.put("n", next);
      cur = next;
    }
    return top;
  }

  /** Containers on the longest path; a scalar adds nothing, an empty container counts. */
  private static int depthOf(Object v) {
    if (v instanceof Map) {
      int max = 0;
      for (final Object c : ((Map<?, ?>) v).values()) {
        max = Math.max(max, depthOf(c));
      }
      return 1 + max;
    }
    if (v instanceof List) {
      int max = 0;
      for (final Object c : (List<?>) v) {
        max = Math.max(max, depthOf(c));
      }
      return 1 + max;
    }
    return 0;
  }

  /** Level 1 is the top map; levels 2..levels-1 chain; the last level has the given shape. */
  private static Object levelNode(int level, int levels, String bottom) {
    final boolean list = bottom.equals("mixed") ? level % 2 == 0 : false;
    if (level == levels) {
      switch (bottom) {
        case "scalar":
          final Map<String, Object> s = new LinkedHashMap<>();
          s.put("n", 1);
          return s;
        case "empty-list":
          return new ArrayList<Object>();
        default:
          return new LinkedHashMap<String, Object>();
      }
    }
    final Object child = levelNode(level + 1, levels, bottom);
    if (list) {
      final List<Object> l = new ArrayList<>();
      l.add(child);
      return l;
    }
    final Map<String, Object> m = new LinkedHashMap<>();
    m.put("n", child);
    return m;
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> mapOfDepth(int levels, String bottom) {
    final Map<String, Object> top = valid();
    top.put("n", levelNode(2, levels, bottom));
    assertThat(depthOf(top)).as("self-check: built depth").isEqualTo(levels);
    return top;
  }

  static Stream<Arguments> mapDepthCases() {
    final List<Arguments> out = new ArrayList<>();
    for (final String bottom : new String[] {"scalar", "empty-list", "empty-map", "mixed"}) {
      for (final int levels : new int[] {65, 99, 100}) {
        out.add(Arguments.of(bottom, levels, false));
      }
      out.add(Arguments.of(bottom, 101, true));
    }
    return out.stream();
  }

  @ParameterizedTest(name = "map {0} levels={1} reject={2}")
  @MethodSource("mapDepthCases")
  void aParsedObjectFollowsTheHundredLevelRule(String bottom, int levels, boolean reject) {
    final Map<String, Object> body = mapOfDepth(levels, bottom);
    if (reject) {
      assertFixed(body);
    } else {
      assertThat(Callbacks.parse(body).getId()).isEqualTo("v-1");
    }
  }

  @Test
  void aParsedObjectNestedBeyondTheBoundIsRejectedWithTheFixedError() {
    assertFixed(mapChain(101));
    assertFixed(mapChain(500));
    assertFixed(mapChain(100000));
  }

  @Test
  void aParsedObjectNestedThroughListsIsBoundedToo() {
    final Map<String, Object> top = valid();
    List<Object> cur = new ArrayList<>();
    top.put("n", cur);
    for (int i = 0; i < 200; i++) {
      final List<Object> next = new ArrayList<>();
      cur.add(next);
      cur = next;
    }
    assertFixed(top);
  }

  @Test
  void aSelfReferencingMapIsRejectedWithTheFixedError() {
    final Map<String, Object> m = valid();
    m.put("self", m);
    assertFixed(m);
  }

  @Test
  void aSelfReferencingListIsRejectedWithTheFixedError() {
    final Map<String, Object> m = valid();
    final List<Object> l = new ArrayList<>();
    l.add(l);
    m.put("self", l);
    assertFixed(m);
  }

  @Test
  void aMutuallyReferencingMapAndListIsRejectedWithTheFixedError() {
    final Map<String, Object> m = valid();
    final List<Object> l = new ArrayList<>();
    l.add(m);
    m.put("loop", l);
    assertFixed(m);
  }

  // --- arrays, sets and shared references in caller-built maps ---

  private static Set<Object> idSet() {
    return Collections.newSetFromMap(new IdentityHashMap<>());
  }

  /** A fresh container of the given kind holding only {@code child} (null: empty). */
  private static Object wrap(String kind, Object child) {
    switch (kind) {
      case "array":
        return child == null ? new Object[0] : new Object[] {child};
      case "set":
        final Set<Object> s = idSet();
        if (child != null) {
          s.add(child);
        }
        return s;
      case "list":
        final List<Object> l = new ArrayList<>();
        if (child != null) {
          l.add(child);
        }
        return l;
      default:
        final Map<String, Object> m = new LinkedHashMap<>();
        if (child != null) {
          m.put("n", child);
        }
        return m;
    }
  }

  /** Top map (level 1) plus containers-1 nested containers cycling through the kinds. */
  private static Map<String, Object> kindChain(int containers, String... kinds) {
    Object cur = null;
    for (int level = containers; level >= 2; level--) {
      cur = wrap(kinds[(level - 2) % kinds.length], cur);
    }
    final Map<String, Object> top = valid();
    top.put("n", cur);
    return top;
  }

  static Stream<Arguments> kindChains() {
    final List<Arguments> out = new ArrayList<>();
    final String[][] shapes = {
      {"array"}, {"set"}, {"map", "list", "array"}, {"array", "set", "list", "map"}
    };
    for (final String[] shape : shapes) {
      out.add(Arguments.of(String.join("/", shape), shape, 100, false));
      out.add(Arguments.of(String.join("/", shape), shape, 101, true));
      out.add(Arguments.of(String.join("/", shape), shape, 5000, true));
    }
    return out.stream();
  }

  @ParameterizedTest(name = "chain {0} containers={2} reject={3}")
  @MethodSource("kindChains")
  void aChainThroughArraysAndSetsFollowsTheHundredLevelRule(
      String label, String[] kinds, int containers, boolean reject) {
    final Map<String, Object> body = kindChain(containers, kinds);
    if (reject) {
      assertFixed(body);
    } else {
      assertThat(Callbacks.parse(body).getId()).isEqualTo("v-1");
    }
  }

  @Test
  void aSelfContainingArrayIsRejectedWithTheFixedError() {
    final Object[] a = new Object[1];
    a[0] = a;
    final Map<String, Object> m = valid();
    m.put("self", a);
    assertFixed(m);
  }

  @Test
  void aSelfContainingSetIsRejectedWithTheFixedError() {
    final Set<Object> s = idSet();
    s.add(s);
    final Map<String, Object> m = valid();
    m.put("self", s);
    assertFixed(m);
  }

  @Test
  void aListContainingAnArrayContainingTheListIsRejectedWithTheFixedError() {
    final List<Object> l = new ArrayList<>();
    final Object[] a = new Object[] {l};
    l.add(a);
    final Map<String, Object> m = valid();
    m.put("self", l);
    assertFixed(m);
  }

  @Test
  void aMapContainingAnArrayContainingTheMapIsRejectedWithTheFixedError() {
    final Map<String, Object> m = valid();
    m.put("self", new Object[] {m});
    assertFixed(m);
  }

  /** {@code depth} levels of {@code [prev, prev]} (same reference twice), kind-specific. */
  private static Object dag(String kind, int depth) {
    Object prev = wrap("list", null);
    for (int i = 1; i < depth; i++) {
      switch (kind) {
        case "map":
          final Map<String, Object> m = new LinkedHashMap<>();
          m.put("a", prev);
          m.put("b", prev);
          prev = m;
          break;
        case "array":
          prev = new Object[] {prev, prev};
          break;
        default:
          final List<Object> l = new ArrayList<>();
          l.add(prev);
          l.add(prev);
          prev = l;
      }
    }
    return prev;
  }

  private static Object child(Object container, int which) {
    if (container instanceof Map) {
      return ((Map<?, ?>) container).get(which == 0 ? "a" : "b");
    }
    if (container instanceof Object[]) {
      return ((Object[]) container)[which];
    }
    return ((List<?>) container).get(which);
  }

  @ParameterizedTest(name = "shared-reference DAG {0}")
  @org.junit.jupiter.params.provider.ValueSource(strings = {"list", "map", "array"})
  @Timeout(10)
  void aSharedReferenceChainIsAcceptedWithoutExponentialWork(String kind) throws Exception {
    final Object value = dag(kind, 41);
    final Map<String, Object> body = valid();
    body.put("n", value);
    // Daemon worker: an exponential walk ignores interrupts, so it must not hold the JVM.
    final java.util.concurrent.CompletableFuture<Validation> f =
        new java.util.concurrent.CompletableFuture<>();
    final Thread t =
        new Thread(
            () -> {
              try {
                f.complete(Callbacks.parse(body));
              } catch (Throwable e) {
                f.completeExceptionally(e);
              }
            });
    t.setDaemon(true);
    t.start();
    final Validation v = f.get(5, java.util.concurrent.TimeUnit.SECONDS);
    assertThat(v.getId()).isEqualTo("v-1");
    Object got = v.raw().get("n");
    Object want = value;
    for (int i = 0; i < 40; i++) {
      got = child(got, i % 2);
      want = child(want, i % 2);
    }
    assertThat(got).isNotNull();
    assertThat(got).isInstanceOfAny(List.class, Map.class, Object[].class);
    assertThat(child(v.raw().get("n"), 1)).isNotNull();
    assertThat(want).isNotNull();
  }

  /** Top map, then a shared subtree first at level 2, again at level 91 after an 89-map chain. */
  private static Map<String, Object> sharedShallowThenDeep(int sharedHeight) {
    Object shared = null;
    for (int i = 0; i < sharedHeight; i++) {
      shared = wrap("map", shared);
    }
    final Map<String, Object> top = valid();
    top.put("a", shared);
    Object cur = shared;
    for (int level = 90; level >= 2; level--) {
      cur = wrap("map", cur);
    }
    top.put("b", cur);
    return top;
  }

  @Test
  void aSharedContainerFirstSeenShallowAndLaterTooDeepIsRejected() {
    assertFixed(sharedShallowThenDeep(12));
  }

  @Test
  void aSharedContainerFirstSeenShallowAndLaterWithinTheBoundIsAccepted() {
    assertThat(Callbacks.parse(sharedShallowThenDeep(10)).getId()).isEqualTo("v-1");
  }

  // --- failures inside java.util.List values ---

  private static final class ThrowingList extends AbstractList<Object> {
    @Override
    public Object get(int index) {
      throw new IllegalStateException("boom secret-detail");
    }

    @Override
    public int size() {
      return 1;
    }
  }

  @SuppressWarnings({"unchecked", "rawtypes"})
  @Test
  void aNonStringKeyInAMapInsideAListIsRejectedWithTheFixedError() {
    final Map bad = new LinkedHashMap();
    bad.put(7, "x");
    final List<Object> l = new ArrayList<>();
    l.add(bad);
    final Map<String, Object> m = valid();
    m.put("items", l);
    assertFixed(m);
  }

  @Test
  void anIterationFailureInsideAListValueIsRejectedWithTheFixedError() {
    final Map<String, Object> m = valid();
    m.put("items", new ThrowingList());
    assertFixed(m);
  }

  @Test
  void anIterationFailureInAListNestedInAListIsRejectedWithTheFixedError() {
    final List<Object> outer = new ArrayList<>();
    outer.add(new ThrowingList());
    final Map<String, Object> m = valid();
    m.put("items", outer);
    assertFixed(m);
  }

  @Test
  void aFailingMapNestedInAListIsRejectedWithTheFixedError() {
    final List<Object> outer = new ArrayList<>();
    outer.add(
        new java.util.AbstractMap<String, Object>() {
          @Override
          public java.util.Set<Map.Entry<String, Object>> entrySet() {
            throw new IllegalStateException("boom secret-detail");
          }
        });
    final Map<String, Object> m = valid();
    m.put("items", outer);
    assertFixed(m);
  }
}
