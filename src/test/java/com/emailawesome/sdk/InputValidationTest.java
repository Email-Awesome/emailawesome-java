package com.emailawesome.sdk;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.emailawesome.sdk.StubServer.Reply;
import com.emailawesome.sdk.errors.BadRequestException;
import com.emailawesome.sdk.model.Callback;
import com.emailawesome.sdk.model.CreateBulkValidationRequest;
import com.emailawesome.sdk.model.CreateValidationRequest;
import com.emailawesome.sdk.model.UploadListRequest;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Local input validation parity: callback method case, callback URL that is
 * missing, empty or only White_Space, path ids on lists, CR/LF in contact_list_id, and multipart
 * filename escaping (WHATWG form encoding).
 */
class InputValidationTest {

  private static final String VALIDATION_WIRE =
      "{\"id\":\"v-1\",\"status\":\"PENDING\",\"email_address\":\"jane@example.com\"}";
  private static final String BULK_WIRE = "{\"accepted_validations\":[],\"rejected_validations\":[]}";
  private static final String LIST_WIRE =
      "{\"id\":\"l-1\",\"name\":\"a.csv\",\"status\":\"PENDING\",\"total_emails\":1}";
  private static final byte[] CSV = "email\na@example.com\n".getBytes(StandardCharsets.UTF_8);

  private static EmailAwesomeClient client(StubServer stub) {
    return EmailAwesomeClient.builder()
        .env(name -> null)
        .apiKey("ea_test_key_123")
        .baseUrl(stub.baseUrl())
        .sleeper(ms -> {})
        .jitter(() -> 0)
        .build();
  }

  private static Callback cb() {
    return Callback.builder().url("https://hooks.example.com/cb").build();
  }

  private static void assertLocalBadRequest(Throwable t, StubServer stub) {
    assertThat(t).isInstanceOf(BadRequestException.class);
    assertThat(((BadRequestException) t).httpStatus()).isEqualTo(400);
    assertThat(stub.requestCount()).isZero();
    // BadRequestException exposes no outcomeUnknown(): a local rejection never reaches the wire,
    // which the zero request count above pins.
  }

  // --- (1) callback method case ---

  @ParameterizedTest
  @ValueSource(strings = {"post", "Post", "POST", "pOsT"})
  void callbackMethodPostIsAcceptedInAnyCaseAndSentAsPost(String method) {
    try (StubServer stub = new StubServer();
        EmailAwesomeClient c = client(stub)) {
      stub.enqueue(Reply.json(201, VALIDATION_WIRE));
      final Callback callback =
          Callback.builder().url("https://hooks.example.com/cb").method(method).build();
      c.validations()
          .create(
              CreateValidationRequest.builder().email("jane@example.com").callback(callback).build());
      assertThat(stub.requestCount()).isEqualTo(1);
      assertThat(stub.requests().get(0).body).contains("\"method\":\"POST\"");
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {"post", "Post", "pOsT"})
  void createBulkAcceptsCallbackMethodPostInAnyCaseAndSendsPost(String method) {
    try (StubServer stub = new StubServer();
        EmailAwesomeClient c = client(stub)) {
      stub.enqueue(Reply.json(200, BULK_WIRE));
      final Callback callback =
          Callback.builder().url("https://hooks.example.com/cb").method(method).build();
      c.validations()
          .createBulk(
              CreateBulkValidationRequest.builder()
                  .emails(Collections.singletonList("a@example.com"))
                  .callback(callback)
                  .build());
      assertThat(stub.requestCount()).isEqualTo(1);
      assertThat(stub.requests().get(0).body).contains("\"method\":\"POST\"");
    }
  }

  // --- (2) callback URL missing, empty or only White_Space ---

  // null, "", ASCII whitespace, NBSP (U+00A0), EM SPACE (U+2003), IDEOGRAPHIC SPACE (U+3000),
  // NEL (U+0085), LINE SEPARATOR (U+2028)
  @ParameterizedTest
  @NullSource
  @ValueSource(
      strings = {"", " ", "\t\n", " ", " ", "　", "  　 ", "\u0085", " "})
  void createRejectsACallbackUrlThatIsMissingEmptyOrOnlyWhiteSpace(String url) {
    try (StubServer stub = new StubServer();
        EmailAwesomeClient c = client(stub)) {
      stub.enqueue(Reply.json(201, VALIDATION_WIRE));
      final Throwable t =
          catchThrowable(
              () ->
                  c.validations()
                      .create(
                          CreateValidationRequest.builder()
                              .email("jane@example.com")
                              .callback(Callback.builder().url(url).build())
                              .build()));
      assertLocalBadRequest(t, stub);
    }
  }

  @ParameterizedTest
  @NullSource
  @ValueSource(strings = {"", "  ", " ", "　"})
  void createBulkRejectsACallbackUrlThatIsMissingEmptyOrOnlyWhiteSpace(String url) {
    try (StubServer stub = new StubServer();
        EmailAwesomeClient c = client(stub)) {
      stub.enqueue(Reply.json(200, BULK_WIRE));
      final Throwable t =
          catchThrowable(
              () ->
                  c.validations()
                      .createBulk(
                          CreateBulkValidationRequest.builder()
                              .emails(Collections.singletonList("a@example.com"))
                              .callback(Callback.builder().url(url).build())
                              .build()));
      assertLocalBadRequest(t, stub);
    }
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "\t", "\n", "\u000b", "\u000c", "\r", "\t \r\n", "\u0085", "\u00a0", "\u1680", "\u2000",
        "\u200a", "\u2028", "\u2029", "\u202f", "\u205f", "\u3000"
      })
  void createRejectsEveryWhiteSpaceCallbackUrl(String url) {
    try (StubServer stub = new StubServer();
        EmailAwesomeClient c = client(stub)) {
      stub.enqueue(Reply.json(201, VALIDATION_WIRE));
      final Throwable t =
          catchThrowable(
              () ->
                  c.validations()
                      .create(
                          CreateValidationRequest.builder()
                              .email("jane@example.com")
                              .callback(Callback.builder().url(url).build())
                              .build()));
      assertLocalBadRequest(t, stub);
    }
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "\t", "\n", "\u000b", "\u000c", "\r", "\t \r\n", "\u0085", "\u00a0", "\u1680", "\u2000",
        "\u200a", "\u2028", "\u2029", "\u202f", "\u205f", "\u3000"
      })
  void createBulkRejectsEveryWhiteSpaceCallbackUrl(String url) {
    try (StubServer stub = new StubServer();
        EmailAwesomeClient c = client(stub)) {
      stub.enqueue(Reply.json(200, BULK_WIRE));
      final Throwable t =
          catchThrowable(
              () ->
                  c.validations()
                      .createBulk(
                          CreateBulkValidationRequest.builder()
                              .emails(Collections.singletonList("a@example.com"))
                              .callback(Callback.builder().url(url).build())
                              .build()));
      assertLocalBadRequest(t, stub);
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {"\u001c", "\u200b", "\ufeff"})
  void createSendsACallbackUrlThatIsNotWhiteSpace(String url) {
    try (StubServer stub = new StubServer();
        EmailAwesomeClient c = client(stub)) {
      stub.enqueue(Reply.json(201, VALIDATION_WIRE));
      c.validations()
          .create(
              CreateValidationRequest.builder()
                  .email("jane@example.com")
                  .callback(Callback.builder().url(url).build())
                  .build());
      assertThat(stub.requestCount()).isEqualTo(1);
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {"\u001c", "\u200b", "\ufeff"})
  void createBulkSendsACallbackUrlThatIsNotWhiteSpace(String url) {
    try (StubServer stub = new StubServer();
        EmailAwesomeClient c = client(stub)) {
      stub.enqueue(Reply.json(200, BULK_WIRE));
      c.validations()
          .createBulk(
              CreateBulkValidationRequest.builder()
                  .emails(Collections.singletonList("a@example.com"))
                  .callback(Callback.builder().url(url).build())
                  .build());
      assertThat(stub.requestCount()).isEqualTo(1);
    }
  }

  // Red today for U+001C: Java treats it as whitespace, but it is not White_Space, so building
  // the callback must not fail.
  @Test
  void aCallbackUrlOfOnlyU001cIsNotBlank() {
    final Callback callback = Callback.builder().url("\u001c").build();
    assertThat(callback.getUrl()).isEqualTo("\u001c");
  }

  // --- (6) path ids on lists (guards: Java already rejects them) ---

  @ParameterizedTest
  @ValueSource(strings = {"", ".", ".."})
  void listsGetRejectsAnInvalidId(String id) {
    try (StubServer stub = new StubServer();
        EmailAwesomeClient c = client(stub)) {
      assertLocalBadRequest(catchThrowable(() -> c.lists().get(id)), stub);
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {"", ".", ".."})
  void listsExportLinkRejectsAnInvalidId(String id) {
    try (StubServer stub = new StubServer();
        EmailAwesomeClient c = client(stub)) {
      assertLocalBadRequest(catchThrowable(() -> c.lists().exportLink(id, null)), stub);
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {"", ".", ".."})
  void listsDownloadRejectsAnInvalidId(String id) {
    try (StubServer stub = new StubServer();
        EmailAwesomeClient c = client(stub)) {
      final java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
      assertLocalBadRequest(catchThrowable(() -> c.lists().download(id, out, null)), stub);
      assertThat(out.size()).isZero();
    }
  }

  // --- (6b) path ids on validations ---

  @ParameterizedTest
  @ValueSource(strings = {"", ".", ".."})
  void validationsGetRejectsAnInvalidId(String id) {
    try (StubServer stub = new StubServer();
        EmailAwesomeClient c = client(stub)) {
      stub.enqueue(Reply.json(200, VALIDATION_WIRE));
      assertLocalBadRequest(catchThrowable(() -> c.validations().get(id)), stub);
    }
  }

  // --- (7) CR or LF in contact_list_id ---

  @ParameterizedTest
  @ValueSource(strings = {"c-1\r\nX-Injected: 1", "c\n1", "c\r1", "\n", "\r"})
  void uploadRejectsCrOrLfInContactListId(String contactListId) {
    try (StubServer stub = new StubServer();
        EmailAwesomeClient c = client(stub)) {
      stub.enqueue(Reply.json(201, LIST_WIRE));
      final Throwable t =
          catchThrowable(
              () ->
                  c.lists()
                      .upload(
                          UploadListRequest.builder()
                              .file(CSV, "a.csv")
                              .contactListId(contactListId)
                              .build()));
      assertLocalBadRequest(t, stub);
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {"c-1\r\nX-Injected: 1", "c\n1", "c\r1", "\n", "\r"})
  void createBulkRejectsCrOrLfInContactListId(String contactListId) {
    try (StubServer stub = new StubServer();
        EmailAwesomeClient c = client(stub)) {
      stub.enqueue(Reply.json(200, BULK_WIRE));
      final Throwable t =
          catchThrowable(
              () ->
                  c.validations()
                      .createBulk(
                          CreateBulkValidationRequest.builder()
                              .emails(Collections.singletonList("a@example.com"))
                              .callback(cb())
                              .contactListId(contactListId)
                              .build()));
      assertLocalBadRequest(t, stub);
    }
  }

  // Guard: an ordinary contact_list_id is sent.
  @Test
  void uploadWithAnOrdinaryContactListIdStillSends() {
    try (StubServer stub = new StubServer();
        EmailAwesomeClient c = client(stub)) {
      stub.enqueue(Reply.json(201, LIST_WIRE));
      c.lists().upload(UploadListRequest.builder().file(CSV, "a.csv").contactListId("c-1").build());
      assertThat(stub.requestCount()).isEqualTo(1);
      assertThat(stub.requests().get(0).body).contains("name=\"contact_list_id\"\r\n\r\nc-1\r\n");
    }
  }

  // --- multipart filename escaping, WHATWG form encoding ---

  private static String sentDisposition(String filename) {
    try (StubServer stub = new StubServer();
        EmailAwesomeClient c = client(stub)) {
      stub.enqueue(Reply.json(201, LIST_WIRE));
      c.lists().upload(UploadListRequest.builder().file(CSV, filename).build());
      assertThat(stub.requestCount()).isEqualTo(1);
      final String body = stub.requests().get(0).body;
      final int start = body.indexOf("filename=\"");
      assertThat(start).isGreaterThanOrEqualTo(0);
      final int end = body.indexOf("\r\nContent-Type:", start);
      return body.substring(start, end);
    }
  }

  // Guards: quote, CR and LF are percent-escaped.
  @Test
  void filenameQuoteIsEscapedAsPercent22() {
    assertThat(sentDisposition("a\"b.csv")).isEqualTo("filename=\"a%22b.csv\"");
  }

  @Test
  void filenameCrAndLfAreEscapedAsPercent0dAndPercent0a() {
    assertThat(sentDisposition("a\rb\nc.csv")).isEqualTo("filename=\"a%0Db%0Ac.csv\"");
  }

  // Guard: WHATWG leaves a backslash unchanged.
  @Test
  void filenameBackslashIsLeftUnchanged() {
    assertThat(sentDisposition("a\\b.csv")).isEqualTo("filename=\"a\\b.csv\"");
  }

  // WHATWG does not escape a literal percent sign.
  @Test
  void filenamePercentSignIsLeftUnchanged() {
    assertThat(sentDisposition("100%.csv")).isEqualTo("filename=\"100%.csv\"");
  }

  @Test
  void filenameThatAlreadyLooksPercentEncodedIsNotDoubleEncoded() {
    assertThat(sentDisposition("a%22b.csv")).isEqualTo("filename=\"a%22b.csv\"");
  }
}
