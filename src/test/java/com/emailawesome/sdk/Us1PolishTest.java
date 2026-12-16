package com.emailawesome.sdk;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.emailawesome.sdk.StubServer.Reply;
import com.emailawesome.sdk.errors.ApiException;
import com.emailawesome.sdk.errors.BadRequestException;
import com.emailawesome.sdk.errors.CallbackParseException;
import com.emailawesome.sdk.errors.EmailAwesomeException;
import com.emailawesome.sdk.errors.ServerException;
import com.emailawesome.sdk.model.Callback;
import com.emailawesome.sdk.model.CreateBulkValidationRequest;
import com.emailawesome.sdk.model.CreateValidationRequest;
import com.emailawesome.sdk.model.Validation;
import com.emailawesome.sdk.model.ValidationStatus;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * US1 polish: local id/email validation, header secrets across the whole
 * error (cause chain and stack text), no retry of a 500 on get, parsed-object callback overload
 * {@code Callbacks.parse(Map<String, Object>)}, and callback objects missing id/status.
 */
class Us1PolishTest {

  private static final String WIRE_BODY =
      "{\"id\":\"v-1\",\"status\":\"PENDING\",\"email_address\":\"jane@example.com\"}";
  private final List<Long> sleeps = Collections.synchronizedList(new ArrayList<>());

  private EmailAwesomeClient client(StubServer stub) {
    return EmailAwesomeClient.builder()
        .env(name -> null)
        .apiKey("ea_test_key_123")
        .baseUrl(stub.baseUrl())
        .sleeper(sleeps::add)
        .jitter(() -> 0)
        .build();
  }

  private static final Callback CB = Callback.builder().url("https://hooks.example.com/cb").build();

  // --- 1. non-blank email ---

  // "", space, tab/newline, NBSP (U+00A0), EM SPACE (U+2003), IDEOGRAPHIC SPACE (U+3000)
  @ParameterizedTest
  @ValueSource(
      strings = {"", "   ", "\t\n", "\u00a0", "\u2003", "\u3000", " \u00a0\u3000 ", "\u0085", "\u2028"})
  void createRejectsABlankEmailLocally(String email) {
    try (StubServer stub = new StubServer();
        EmailAwesomeClient c = client(stub)) {
      stub.enqueue(Reply.json(201, WIRE_BODY));
      assertThatThrownBy(
              () ->
                  c.validations()
                      .create(CreateValidationRequest.builder().email(email).callback(CB).build()))
          .isInstanceOf(BadRequestException.class);
      assertThat(stub.requestCount()).isZero();
    }
  }

  // Guard: U+001C is not Unicode White_Space, so it is not blank (String.trim() would strip it).
  @Test
  void createWithOnlyU001cIsNotBlankAndIsSent() {
    try (StubServer stub = new StubServer();
        EmailAwesomeClient c = client(stub)) {
      stub.enqueue(Reply.json(201, WIRE_BODY));
      c.validations()
          .create(CreateValidationRequest.builder().email("\u001c").callback(CB).build());
      assertThat(stub.requestCount()).isEqualTo(1);
    }
  }

  // Guard: bulk entries are not checked per entry; the API reports them as rejected.
  @ParameterizedTest
  @ValueSource(strings = {"", "  ", "\n", "\u00a0", "\u3000"})
  void createBulkSendsABlankEntryWithNoLocalError(String blank) {
    try (StubServer stub = new StubServer();
        EmailAwesomeClient c = client(stub)) {
      stub.enqueue(Reply.json(200, "{\"accepted_validations\":[],\"rejected_validations\":[]}"));
      c.validations()
          .createBulk(
              CreateBulkValidationRequest.builder()
                  .emails(Arrays.asList("a@example.com", blank, "b@example.com"))
                  .callback(CB)
                  .build());
      assertThat(stub.requestCount()).isEqualTo(1);
    }
  }

  @Test
  void createWithANormalEmailStillSends() {
    try (StubServer stub = new StubServer();
        EmailAwesomeClient c = client(stub)) {
      stub.enqueue(Reply.json(201, WIRE_BODY));
      c.validations()
          .create(CreateValidationRequest.builder().email("jane@example.com").callback(CB).build());
      assertThat(stub.requestCount()).isEqualTo(1);
    }
  }

  // --- 2. id validation (guards) ---

  @ParameterizedTest
  @ValueSource(strings = {"", ".", ".."})
  void getRejectsAnInvalidIdLocally(String id) {
    try (StubServer stub = new StubServer();
        EmailAwesomeClient c = client(stub)) {
      stub.enqueue(Reply.json(200, WIRE_BODY));
      assertThatThrownBy(() -> c.validations().get(id)).isInstanceOf(BadRequestException.class);
      assertThat(stub.requestCount()).isZero();
    }
  }

  // Guard: ids are rejected for path safety, not blankness; whitespace-only ids are sent (encoded).
  @ParameterizedTest
  @ValueSource(strings = {" ", "\t\n", "\u00a0", "\u3000"})
  void getSendsAWhitespaceOnlyId(String id) {
    try (StubServer stub = new StubServer();
        EmailAwesomeClient c = client(stub)) {
      stub.enqueue(Reply.json(200, WIRE_BODY));
      c.validations().get(id);
      assertThat(stub.requestCount()).isEqualTo(1);
    }
  }

  @Test
  void getWithANormalIdStillSends() {
    try (StubServer stub = new StubServer();
        EmailAwesomeClient c = client(stub)) {
      stub.enqueue(Reply.json(200, WIRE_BODY));
      assertThat(c.validations().get("v-1").getId()).isEqualTo("v-1");
      assertThat(stub.requestCount()).isEqualTo(1);
    }
  }

  // --- 3. header secrets absent from the whole error ---

  private static final String SECRET = "hdr-Secret-Value-9f3a";

  private static String everything(Throwable top) {
    final StringBuilder sb = new StringBuilder();
    final Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
    final List<Throwable> todo = new ArrayList<>();
    todo.add(top);
    while (!todo.isEmpty()) {
      final Throwable t = todo.remove(0);
      if (t == null || !seen.add(t)) {
        continue;
      }
      final StringWriter sw = new StringWriter();
      t.printStackTrace(new PrintWriter(sw));
      sb.append(t.getMessage()).append('\n').append(t).append('\n').append(sw).append('\n');
      for (final StackTraceElement e : t.getStackTrace()) {
        sb.append(e).append('\n');
      }
      todo.add(t.getCause());
      todo.addAll(Arrays.asList(t.getSuppressed()));
    }
    return sb.toString();
  }

  private EmailAwesomeException createWithSecret(Reply reply) {
    try (StubServer stub = new StubServer();
        EmailAwesomeClient c = client(stub)) {
      stub.enqueue(reply);
      final Map<String, String> headers = new HashMap<>();
      headers.put("Authorization", SECRET);
      final Callback cb =
          Callback.builder().url("https://hooks.example.com/cb").headers(headers).build();
      try {
        c.validations()
            .create(CreateValidationRequest.builder().email("jane@example.com").callback(cb).build());
      } catch (EmailAwesomeException e) {
        return e;
      }
      throw new AssertionError("expected EmailAwesomeException");
    }
  }

  @Test
  void a400EchoingTheHeaderValueLeaksNothingInTheWholeChainOrStackText() {
    final EmailAwesomeException e = createWithSecret(Reply.text(400, "bad header " + SECRET));
    assertThat(everything(e)).doesNotContain(SECRET);
    assertThat(((ApiException) e).rawBody()).doesNotContain(SECRET);
  }

  @Test
  void aDroppedConnectionLeaksNoHeaderValueInTheWholeChainOrStackText() {
    final EmailAwesomeException e = createWithSecret(Reply.dropConnection());
    assertThat(everything(e)).doesNotContain(SECRET);
  }

  // --- 4. a 500 on get is not retried ---

  @Test
  void a500OnGetWithDefaultRetriesMakesOneRequestAndNoSleeps() {
    try (StubServer stub = new StubServer();
        EmailAwesomeClient c = client(stub)) {
      stub.fallback(Reply.json(500, "{\"errors\":[{\"message\":\"boom\"}]}"));
      assertThatThrownBy(() -> c.validations().get("v-1")).isInstanceOf(ServerException.class);
      assertThat(stub.requestCount()).isEqualTo(1);
      assertThat(sleeps).isEmpty();
    }
  }

  // --- 5. parsed-object overload ---

  private static Map<String, Object> wireMap() {
    final Map<String, Object> m = new HashMap<>();
    m.put("id", "v-9");
    m.put("status", "COMPLETE");
    m.put("email_address", "jane@example.com");
    m.put("email_address_status", "VALID");
    m.put("creation_date", "2026-11-01T10:00:00Z");
    m.put("last_modification_date", "2026-11-01T10:00:05Z");
    return m;
  }

  @Test
  void parsedObjectOverloadReturnsTheSameValidationAsTheStringOverload() {
    final Map<String, Object> m = wireMap();
    m.put("extra_thing", Collections.singletonMap("a", 1));
    final Validation fromMap = Callbacks.parse(m);
    final Validation fromString =
        Callbacks.parse(
            "{\"id\":\"v-9\",\"status\":\"COMPLETE\",\"email_address\":\"jane@example.com\","
                + "\"email_address_status\":\"VALID\",\"creation_date\":\"2026-11-01T10:00:00Z\","
                + "\"last_modification_date\":\"2026-11-01T10:00:05Z\",\"extra_thing\":{\"a\":1}}");
    assertThat(fromMap.getId()).isEqualTo("v-9");
    assertThat(fromMap.getStatus()).isEqualTo(ValidationStatus.COMPLETE);
    assertThat(fromMap.getEmailAddress()).isEqualTo("jane@example.com");
    assertThat(fromMap.raw()).isEqualTo(fromString.raw());
  }

  @Test
  void parsedObjectOverloadRejectsNullWithoutACause() {
    assertThatThrownBy(() -> Callbacks.parse((Map<String, Object>) null))
        .isInstanceOf(CallbackParseException.class)
        .hasNoCause();
  }

  // --- 6. required id/status ---

  private static Map<String, Object> with(Object id, Object status) {
    final Map<String, Object> m = new HashMap<>();
    m.put("email_address", "secret@example.com");
    if (id != MISSING) {
      m.put("id", id);
    }
    if (status != MISSING) {
      m.put("status", status);
    }
    return m;
  }

  private static final Object MISSING = new Object();

  private static String json(String id, String status) {
    return "{\"email_address\":\"secret@example.com\""
        + (id == null ? "" : ",\"id\":" + id)
        + (status == null ? "" : ",\"status\":" + status)
        + "}";
  }

  private static void assertRejected(Runnable r) {
    assertThatThrownBy(r::run)
        .isInstanceOf(CallbackParseException.class)
        .hasNoCause()
        .satisfies(
            t -> {
              assertThat(t.getMessage()).doesNotContain("secret@example.com");
              assertThat(t.getMessage()).doesNotContain("v-1").doesNotContain("COMPLETE");
            });
  }

  @Test
  void parsedObjectMissingOrNonStringIdOrStatusIsRejected() {
    assertRejected(() -> Callbacks.parse(with(MISSING, "COMPLETE")));
    assertRejected(() -> Callbacks.parse(with("v-1", MISSING)));
    assertRejected(() -> Callbacks.parse(with(MISSING, MISSING)));
    assertRejected(() -> Callbacks.parse(with(5, "COMPLETE")));
    assertRejected(() -> Callbacks.parse(with(null, "COMPLETE")));
    assertRejected(() -> Callbacks.parse(with("v-1", 5)));
    assertRejected(() -> Callbacks.parse(with("v-1", Collections.singletonMap("a", 1))));
    assertRejected(() -> Callbacks.parse(with(Collections.singletonList("v-1"), "COMPLETE")));
  }

  @Test
  void jsonTextBytesAndStreamMissingOrNonStringIdOrStatusAreRejected() {
    final String[] bodies = {
      json(null, "\"COMPLETE\""),
      json("\"v-1\"", null),
      json(null, null),
      json("5", "\"COMPLETE\""),
      json("null", "\"COMPLETE\""),
      json("\"v-1\"", "5"),
      json("\"v-1\"", "{\"a\":1}"),
      json("[\"v-1\"]", "\"COMPLETE\""),
    };
    for (final String body : bodies) {
      assertRejected(() -> Callbacks.parse(body));
      assertRejected(() -> Callbacks.parse(body.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
      assertRejected(
          () ->
              Callbacks.parse(
                  new java.io.ByteArrayInputStream(
                      body.getBytes(java.nio.charset.StandardCharsets.UTF_8))));
    }
  }

  @Test
  void otherMissingFieldsAreTolerated() {
    final Validation v = Callbacks.parse("{\"id\":\"v-1\",\"status\":\"COMPLETE\"}");
    assertThat(v.getId()).isEqualTo("v-1");
    assertThat(v.getStatus()).isEqualTo(ValidationStatus.COMPLETE);
    assertThat(v.getEmailAddress()).isNull();
    assertThat(v.getCreationDate()).isNull();
  }

  @Test
  void unknownStatusValueAndExtraFieldsAreTolerated() {
    final Validation v = Callbacks.parse("{\"id\":\"v-1\",\"status\":\"SOMETHING_NEW\",\"extra\":1}");
    assertThat(v.getStatus().raw()).isEqualTo("SOMETHING_NEW");
    assertThat(v.raw()).containsKey("extra");
  }

  // ---- parse(Map) key types and nested copy failures ----

  private static final class ThrowingMap extends java.util.AbstractMap<String, Object> {
    @Override
    public Set<Map.Entry<String, Object>> entrySet() {
      throw new IllegalStateException("boom secret-detail");
    }
  }

  @SuppressWarnings({"unchecked", "rawtypes"})
  private static Map<String, ?> polluted(Map raw) {
    return (Map<String, ?>) raw;
  }

  private static void assertFixedParseFailure(Map<String, ?> body) {
    assertThatThrownBy(() -> Callbacks.parse(body))
        .isInstanceOf(CallbackParseException.class)
        .hasMessage("Malformed callback body")
        .hasNoCause();
  }

  @SuppressWarnings({"unchecked", "rawtypes"})
  @Test
  void parseMapRejectsNonStringKeyAtTopLevel() {
    final Map raw = new java.util.LinkedHashMap();
    raw.put(1, "x");
    raw.put("id", "v-1");
    raw.put("status", "COMPLETE");
    assertFixedParseFailure(polluted(raw));
  }

  @SuppressWarnings({"unchecked", "rawtypes"})
  @Test
  void parseMapRejectsNonStringKeyInNestedMap() {
    final Map nested = new java.util.LinkedHashMap();
    nested.put(2, "y");
    final Map raw = new java.util.LinkedHashMap();
    raw.put("id", "v-1");
    raw.put("status", "COMPLETE");
    raw.put("meta", nested);
    assertFixedParseFailure(polluted(raw));
  }

  @Test
  void parseMapWrapsTopLevelIterationFailure() {
    assertFixedParseFailure(new ThrowingMap());
  }

  @Test
  void parseMapWrapsNestedIterationFailure() {
    final Map<String, Object> raw = new java.util.LinkedHashMap<>();
    raw.put("id", "v-1");
    raw.put("status", "COMPLETE");
    raw.put("meta", new ThrowingMap());
    assertFixedParseFailure(raw);
  }

  @SuppressWarnings("unchecked")
  @Test
  void parseMapValidInputStillParsesWithUnmodifiableRaw() {
    final Map<String, Object> nested = new java.util.LinkedHashMap<>();
    nested.put("k", "v");
    final Map<String, Object> raw = new java.util.LinkedHashMap<>();
    raw.put("id", "v-1");
    raw.put("status", "COMPLETE");
    raw.put("meta", nested);
    final Validation v = Callbacks.parse(raw);
    assertThat(v.getId()).isEqualTo("v-1");
    assertThatThrownBy(() -> v.raw().put("x", 1))
        .isInstanceOf(UnsupportedOperationException.class);
    assertThatThrownBy(() -> ((Map<String, Object>) v.raw().get("meta")).put("x", 1))
        .isInstanceOf(UnsupportedOperationException.class);
  }
}
