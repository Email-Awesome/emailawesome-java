package com.emailawesome.sdk;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.emailawesome.sdk.StubServer.Reply;
import com.emailawesome.sdk.errors.ApiException;
import com.emailawesome.sdk.errors.CallbackParseException;
import com.emailawesome.sdk.model.CreateBulkValidationRequest;
import com.emailawesome.sdk.model.CreateValidationRequest;
import com.emailawesome.sdk.model.RealtimeMode;
import com.emailawesome.sdk.model.UploadListRequest;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Malformed 2xx bodies: every operation that parses an object from
 * a 2xx body raises exactly the base {@link ApiException} (not a subclass) with the real HTTP
 * status, empty codes and messages, and no cause. Message text is not asserted.
 *
 * <p>Rules: an explicit JSON null list means empty; a Validation missing a string
 * {@code id} or {@code status} is malformed; one leading UTF-8 BOM is stripped from a
 * callback body.
 *
 * <p>Cases are a table. {@code reject} rows must raise ApiException; {@code accept} rows are
 * guards that must keep succeeding.
 */
class MalformedBodyTest {

  private static final String KEY = "ea_test_key_123";

  /** An operation under test, with its success status and a valid body. */
  enum Op {
    CREATE(201, "{\"id\":\"v1\",\"status\":\"pending\"}", c -> c.validations().create(
        CreateValidationRequest.builder().email("a@example.com").build())),
    CREATE_BULK(201, "{\"accepted_validations\":[{\"id\":\"v1\",\"status\":\"pending\"}],"
        + "\"rejected_validations\":[]}", c -> c.validations().createBulk(
        CreateBulkValidationRequest.builder()
            .emails(Collections.singletonList("a@example.com")).build())),
    GET(200, "{\"id\":\"v1\",\"status\":\"pending\"}", c -> c.validations().get("v1")),
    LISTS_UPLOAD(201, "{\"id\":\"l-1\",\"name\":\"e.csv\",\"status\":\"PENDING\"}",
        c -> c.lists().upload(UploadListRequest.builder()
            .file("a@example.com\n".getBytes(StandardCharsets.UTF_8), "e.csv").build())),
    LISTS_GET(200, "{\"id\":\"l-1\",\"name\":\"e.csv\",\"status\":\"IN_PROGRESS\"}",
        c -> c.lists().get("l-1")),
    LISTS_EXPORT_LINK(201, "{\"download_link\":\"https://files.example.com/x\"}",
        c -> c.lists().exportLink("l-1", null)),
    REALTIME_STANDARD(200, "{\"email_address\":\"a@example.com\",\"status\":\"valid\"}",
        c -> c.realtime().validate("a@example.com", RealtimeMode.STANDARD)),
    REALTIME_EXTENDED(200, "{\"email_address\":\"a@example.com\",\"status\":\"valid\"}",
        c -> c.realtime().validate("a@example.com", RealtimeMode.EXTENDED)),
    ACCOUNT(200, "{\"balance\":10}", c -> c.account().status());

    final int status;
    final String valid;
    final Consumer<EmailAwesomeClient> call;

    Op(int status, String valid, Consumer<EmailAwesomeClient> call) {
      this.status = status;
      this.valid = valid;
      this.call = call;
    }
  }

  private static final String V = "{\"id\":\"v1\",\"status\":\"pending\"}";
  private static final String[] SCALARS = {
    "email_address", "status", "classification", "validator", "domain", "root_domain",
    "inferred_email_provider"
  };

  private static Arguments row(Op op, String label, String body, boolean reject) {
    return Arguments.of(op, label, body, reject);
  }

  private static void generic(List<Arguments> out, Op op) {
    out.add(row(op, "empty body", "", true));
    out.add(row(op, "json array", "[]", true));
    out.add(row(op, "json string", "\"x\"", true));
    out.add(row(op, "json number", "5", true));
    out.add(row(op, "json true", "true", true));
    out.add(row(op, "json null", "null", true));
    out.add(row(op, "trailing text after object", op.valid + " trailing", true));
    out.add(row(op, "trailing second object", op.valid + "{}", true));
    out.add(row(op, "plain non-json text", "hello", true));
    out.add(row(op, "valid body", op.valid, false));
  }

  static Stream<Arguments> table() {
    final List<Arguments> t = new ArrayList<>();
    for (final Op op : Op.values()) {
      generic(t, op);
    }
    // create / get: id and status of a Validation (string, present).
    for (final Op op : new Op[] {Op.CREATE, Op.GET}) {
      t.add(row(op, "missing id", "{\"status\":\"pending\"}", true));
      t.add(row(op, "missing status", "{\"id\":\"v1\"}", true));
      t.add(row(op, "null id", "{\"id\":null,\"status\":\"pending\"}", true));
      t.add(row(op, "non-string id", "{\"id\":5,\"status\":\"pending\"}", true));
      t.add(row(op, "non-string status", "{\"id\":\"v1\",\"status\":5}", true));
      t.add(row(op, "empty object", "{}", true));
      t.add(row(op, "null status", "{\"id\":\"v1\",\"status\":null}", true));
      t.add(row(op, "boolean status", "{\"id\":\"v1\",\"status\":true}", true));
      t.add(row(op, "object status", "{\"id\":\"v1\",\"status\":{}}", true));
    }
    // createBulk: lists.
    final Op b = Op.CREATE_BULK;
    t.add(row(b, "missing lists are empty", "{}", false));
    t.add(row(b, "null accepted is empty", "{\"accepted_validations\":null}", false));
    t.add(row(b, "null rejected is empty", "{\"rejected_validations\":null}", false));
    t.add(row(b, "accepted string", "{\"accepted_validations\":\"x\"}", true));
    t.add(row(b, "accepted object", "{\"accepted_validations\":{}}", true));
    t.add(row(b, "accepted number", "{\"accepted_validations\":5}", true));
    t.add(row(b, "rejected string", "{\"rejected_validations\":\"x\"}", true));
    t.add(row(b, "rejected object", "{\"rejected_validations\":{}}", true));
    t.add(row(b, "accepted non-object element", "{\"accepted_validations\":[" + V + ",5]}", true));
    t.add(row(b, "accepted string element", "{\"accepted_validations\":[\"x\"]}", true));
    t.add(row(b, "accepted null element", "{\"accepted_validations\":[null]}", true));
    t.add(row(b, "accepted array element", "{\"accepted_validations\":[[]]}", true));
    t.add(row(b, "rejected non-object element", "{\"rejected_validations\":[5]}", true));
    t.add(row(b, "rejected null element", "{\"rejected_validations\":[null]}", true));
    t.add(row(b, "accepted element missing id", "{\"accepted_validations\":[{\"status\":\"p\"}]}", true));
    t.add(row(b, "accepted element missing status", "{\"accepted_validations\":[{\"id\":\"v\"}]}", true));
    t.add(row(b, "accepted element non-string id",
        "{\"accepted_validations\":[{\"id\":1,\"status\":\"p\"}]}", true));
    t.add(row(b, "accepted element null status",
        "{\"accepted_validations\":[{\"id\":\"v\",\"status\":null}]}", true));
    t.add(row(b, "accepted element non-string status",
        "{\"accepted_validations\":[{\"id\":\"v\",\"status\":5}]}", true));
    // realtime, both modes: wrong-typed scalars, mx_records, ips; null lists are empty.
    for (final Op op : new Op[] {Op.REALTIME_STANDARD, Op.REALTIME_EXTENDED}) {
      for (final String f : SCALARS) {
        t.add(row(op, f + " number", "{\"" + f + "\":5}", true));
        t.add(row(op, f + " boolean", "{\"" + f + "\":true}", true));
        t.add(row(op, f + " array", "{\"" + f + "\":[]}", true));
        t.add(row(op, f + " object", "{\"" + f + "\":{}}", true));
        t.add(row(op, f + " string", "{\"" + f + "\":\"x\"}", false));
      }
      t.add(row(op, "pref fractional", "{\"mx_records\":[{\"pref\":1.5,\"hostname\":\"h\"}]}", true));
      t.add(row(op, "pref string", "{\"mx_records\":[{\"pref\":\"5\",\"hostname\":\"h\"}]}", true));
      t.add(row(op, "pref boolean", "{\"mx_records\":[{\"pref\":true,\"hostname\":\"h\"}]}", true));
      t.add(row(op, "pref out of int range",
          "{\"mx_records\":[{\"pref\":99999999999,\"hostname\":\"h\"}]}", true));
      t.add(row(op, "pref int max",
          "{\"mx_records\":[{\"pref\":2147483647,\"hostname\":\"h\"}]}", false));
      t.add(row(op, "pref int min",
          "{\"mx_records\":[{\"pref\":-2147483648,\"hostname\":\"h\"}]}", false));
      t.add(row(op, "pref int max plus one",
          "{\"mx_records\":[{\"pref\":2147483648,\"hostname\":\"h\"}]}", true));
      t.add(row(op, "pref int min minus one",
          "{\"mx_records\":[{\"pref\":-2147483649,\"hostname\":\"h\"}]}", true));
      t.add(row(op, "hostname number", "{\"mx_records\":[{\"pref\":10,\"hostname\":5}]}", true));
      t.add(row(op, "mx_records string", "{\"mx_records\":\"x\"}", true));
      t.add(row(op, "mx_records object", "{\"mx_records\":{}}", true));
      t.add(row(op, "mx_records non-object element", "{\"mx_records\":[5]}", true));
      t.add(row(op, "ips string", "{\"ips\":\"1.2.3.4\"}", true));
      t.add(row(op, "ips object", "{\"ips\":{}}", true));
      t.add(row(op, "ips non-string element", "{\"ips\":[\"1.2.3.4\",5]}", true));
      t.add(row(op, "ips null element", "{\"ips\":[null]}", true));
      t.add(row(op, "mx_records null is empty", "{\"mx_records\":null}", false));
      t.add(row(op, "ips null is empty", "{\"ips\":null}", false));
      t.add(row(op, "lists missing are empty", "{}", false));
      t.add(row(op, "pref 2.5 fractional", "{\"mx_records\":[{\"pref\":2.5,\"hostname\":\"h\"}]}", true));
      t.add(row(op, "pref 3e9 beyond int", "{\"mx_records\":[{\"pref\":3e9,\"hostname\":\"h\"}]}", true));
      t.add(row(op, "integral pref", "{\"mx_records\":[{\"pref\":10,\"hostname\":\"h\"}]}", false));
    }
    // account status: balance, nested objects.
    final Op a = Op.ACCOUNT;
    t.add(row(a, "balance fractional", "{\"balance\":1.5}", true));
    t.add(row(a, "balance 10.5 fractional", "{\"balance\":10.5}", true));
    t.add(row(a, "balance boolean", "{\"balance\":true}", true));
    t.add(row(a, "balance string", "{\"balance\":\"5\"}", true));
    t.add(row(a, "balance above long", "{\"balance\":9223372036854775808}", true));
    t.add(row(a, "balance below long", "{\"balance\":-9223372036854775809}", true));
    t.add(row(a, "balance exponent beyond long", "{\"balance\":1e30}", true));
    t.add(row(a, "balance 1e400 is infinity", "{\"balance\":1e400}", true));
    t.add(row(a, "balance array", "{\"balance\":[]}", true));
    t.add(row(a, "balance long max", "{\"balance\":9223372036854775807}", false));
    t.add(row(a, "balance missing", "{}", false));
    t.add(row(a, "balance null", "{\"balance\":null}", false));
    for (final String f : new String[] {"subscription", "top_up"}) {
      t.add(row(a, f + " string", "{\"" + f + "\":\"x\"}", true));
      t.add(row(a, f + " number", "{\"" + f + "\":5}", true));
      t.add(row(a, f + " array", "{\"" + f + "\":[]}", true));
      t.add(row(a, f + " boolean", "{\"" + f + "\":false}", true));
      t.add(row(a, f + " null", "{\"" + f + "\":null}", false));
      t.add(row(a, f + " object", "{\"" + f + "\":{}}", false));
    }
    t.add(row(a, "plan string", "{\"subscription\":{\"plan\":\"x\"}}", true));
    t.add(row(a, "plan number", "{\"subscription\":{\"plan\":5}}", true));
    t.add(row(a, "plan array", "{\"subscription\":{\"plan\":[]}}", true));
    t.add(row(a, "plan null", "{\"subscription\":{\"plan\":null}}", false));
    t.add(row(a, "plan object", "{\"subscription\":{\"plan\":{\"n\":1}}}", false));
    return t.stream();
  }

  private StubServer server;
  private EmailAwesomeClient client;

  @BeforeEach
  void setUp() {
    server = new StubServer();
    client =
        EmailAwesomeClient.builder()
            .apiKey(KEY)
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

  @ParameterizedTest(name = "[{index}] {0}: {1}")
  @MethodSource("table")
  void malformedTwoXxBody(Op op, String label, String body, boolean reject) {
    server.enqueue(Reply.json(op.status, body));
    if (!reject) {
      assertThatCode(() -> op.call.accept(client)).doesNotThrowAnyException();
      return;
    }
    assertThatThrownBy(() -> op.call.accept(client))
        .isInstanceOf(ApiException.class)
        .satisfies(
            t -> {
              assertThat(t.getClass()).isEqualTo(ApiException.class);
              final ApiException e = (ApiException) t;
              assertThat(e.httpStatus()).isEqualTo(op.status);
              assertThat(e.codes()).isEmpty();
              assertThat(e.messages()).isEmpty();
              assertThat(e.getCause()).isNull();
            });
    assertThat(server.requestCount()).isEqualTo(1);
  }

  // ---- integral notation: judged by value, not spelling ----

  static Stream<Arguments> integralBalances() {
    return Stream.of(
        Arguments.of("10.0", 10L),
        Arguments.of("1e1", 10L),
        Arguments.of("-3.0", -3L),
        Arguments.of("1e15", 1_000_000_000_000_000L));
  }

  @ParameterizedTest(name = "balance {0}")
  @MethodSource("integralBalances")
  void integralBalanceNotationIsAccepted(String text, long expected) {
    server.enqueue(Reply.json(200, "{\"balance\":" + text + "}"));
    assertThat(client.account().status().getBalance()).isEqualTo(expected);
  }

  static Stream<Arguments> integralPrefs() {
    final List<Arguments> out = new ArrayList<>();
    for (final RealtimeMode mode : RealtimeMode.values()) {
      out.add(Arguments.of(mode, "10.0", 10));
      out.add(Arguments.of(mode, "1e1", 10));
      out.add(Arguments.of(mode, "-3.0", -3));
    }
    return out.stream();
  }

  @ParameterizedTest(name = "{0} pref {1}")
  @MethodSource("integralPrefs")
  void integralPrefNotationIsAccepted(RealtimeMode mode, String text, int expected) {
    server.enqueue(
        Reply.json(200, "{\"mx_records\":[{\"pref\":" + text + ",\"hostname\":\"h\"}]}"));
    assertThat(client.realtime().validate("a@example.com", mode).getMxRecords().get(0).getPref())
        .isEqualTo(expected);
  }

  // ---- one leading UTF-8 BOM is stripped from a callback body ----

  private static final String BOM = "﻿";

  @Test
  void callbackStringWithLeadingBomIsParsed() {
    assertThat(com.emailawesome.sdk.Callbacks.parse(BOM + V).getId()).isEqualTo("v1");
  }

  @Test
  void callbackBytesWithLeadingBomAreParsed() {
    final byte[] raw = V.getBytes(StandardCharsets.UTF_8);
    final byte[] bytes = new byte[raw.length + 3];
    bytes[0] = (byte) 0xEF;
    bytes[1] = (byte) 0xBB;
    bytes[2] = (byte) 0xBF;
    System.arraycopy(raw, 0, bytes, 3, raw.length);
    assertThat(com.emailawesome.sdk.Callbacks.parse(bytes).getId()).isEqualTo("v1");
  }

  @Test
  void callbackStreamWithLeadingBomIsParsed() {
    final byte[] raw = (BOM + V).getBytes(StandardCharsets.UTF_8);
    assertThat(com.emailawesome.sdk.Callbacks.parse(new ByteArrayInputStream(raw)).getId())
        .isEqualTo("v1");
  }

  @Test
  void callbackWithTwoLeadingBomsIsRejected() {
    assertThatThrownBy(() -> com.emailawesome.sdk.Callbacks.parse(BOM + BOM + V))
        .isInstanceOf(CallbackParseException.class);
  }

  @Test
  void callbackWithoutBomStillParses() {
    assertThat(com.emailawesome.sdk.Callbacks.parse(V).getId()).isEqualTo("v1");
  }

  @Test
  void callbackBomIsNotStrippedFromTheMiddle() {
    assertThatThrownBy(() -> com.emailawesome.sdk.Callbacks.parse("{" + BOM + "\"id\":\"v1\",\"status\":\"p\"}"))
        .isInstanceOf(CallbackParseException.class);
  }

  @Test
  void callbackBomOnlyIsRejected() {
    assertThatThrownBy(() -> com.emailawesome.sdk.Callbacks.parse(BOM))
        .isInstanceOf(CallbackParseException.class);
    assertThatThrownBy(
            () -> com.emailawesome.sdk.Callbacks.parse(BOM.getBytes(StandardCharsets.UTF_8)))
        .isInstanceOf(CallbackParseException.class);
  }

  @Test
  void callbackBomThenNonObjectIsRejected() {
    assertThatThrownBy(() -> com.emailawesome.sdk.Callbacks.parse(BOM + "[]"))
        .isInstanceOf(CallbackParseException.class);
    assertThatThrownBy(
            () -> com.emailawesome.sdk.Callbacks.parse((BOM + "[]").getBytes(StandardCharsets.UTF_8)))
        .isInstanceOf(CallbackParseException.class);
  }
}
