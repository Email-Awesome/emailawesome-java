package com.emailawesome.sdk;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.emailawesome.sdk.StubServer.Reply;
import com.emailawesome.sdk.errors.ApiException;
import com.emailawesome.sdk.errors.BadRequestException;
import com.emailawesome.sdk.errors.ConnectionException;
import com.emailawesome.sdk.errors.DuplicateListUploadException;
import com.emailawesome.sdk.errors.NotFoundException;
import com.emailawesome.sdk.errors.ServerException;
import com.emailawesome.sdk.model.EmailAddressStatus;
import com.emailawesome.sdk.model.ListExport;
import com.emailawesome.sdk.model.UploadListRequest;
import com.emailawesome.sdk.model.ValidationList;
import com.emailawesome.sdk.model.ValidationListDetails;
import com.emailawesome.sdk.model.ValidationStatus;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.http.HttpRequest;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Flow;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Interface that the implementation must provide (all public unless stated):
 *
 * <pre>
 * EmailAwesomeClient#lists() : Lists
 * Lists#upload(UploadListRequest) : ValidationList            // POST /api/validations/lists_bulk?include_emails=false, never retried
 * Lists#get(String listId) : ValidationListDetails            // GET /api/validations/lists/{id}, retried
 * Lists#exportLink(String listId, Set&lt;EmailAddressStatus&gt; statuses) : ListExport
 *     // POST /api/validations/lists/{id}/export[?status=A&amp;status=B], null/empty = no query, retried
 * Lists#download(String listId, Path destination, Set&lt;EmailAddressStatus&gt; statuses) : void
 * Lists#download(String listId, OutputStream destination, Set&lt;EmailAddressStatus&gt; statuses) : void
 *     // export link (retried) then streamed GET of download_link, no auth header, redirects not followed
 *
 * model.UploadListRequest.builder().file(Path) | .file(InputStream, String filename)
 *     | .file(byte[], String filename)  .contactListId(String).build()
 * model.ValidationList: getId, getName, getStatus (String), getTotalEmails (Integer), getCreationDate,
 *     getLastModificationDate, raw() : Map&lt;String,Object&gt;
 * model.ValidationListDetails: getId, getName, getStatus (ValidationStatus), getProgress (Double),
 *     getEmailMetrics() : ValidationListDetails.EmailMetrics {getValidEmails, getInvalidEmails,
 *     getUnknownEmails, getCatchAllEmails, getPendingEmails : Integer},
 *     getValidationEmailMetrics() : ValidationListDetails.ValidationMetrics {getPending, getCompleted,
 *     getFailed, getInProgress : Integer}, getBillingDebitTransaction() :
 *     ValidationListDetails.BillingDebitTransaction {getId, getCredits : String} (null when null/absent),
 *     getCreationDate, getLastModificationDate, raw()
 * model.ListExport: getId, getDownloadLink
 * Multipart: a part named file (filename, exact bytes) and, when given, a part named contact_list_id;
 * consistent boundary and closing delimiter. Part order and part Content-Type are not pinned.
 * Download to a non-2xx or redirect response: ApiException with that httpStatus; mid-stream failure:
 * ConnectionException. A Path destination the SDK created is deleted on any
 * failure; a pre-existing destination is never deleted (unchanged when the failure precedes the first
 * body byte, e.g. a non-2xx link response; content unspecified after a mid-stream failure).
 * The caller's OutputStream is flushed, never closed.
 * </pre>
 */
class ListsTest {

  private static final String LIST_WIRE =
      "{\"id\":\"l-1\",\"name\":\"emails.csv\",\"status\":\"PENDING\",\"total_emails\":3,"
          + "\"creation_date\":\"2026-11-01T10:00:00Z\",\"last_modification_date\":\"2026-11-01T10:00:01Z\"}";
  private static final String DETAILS_WIRE =
      "{\"id\":\"l-1\",\"name\":\"emails.csv\",\"status\":\"IN_PROGRESS\",\"progress\":42.5,"
          + "\"email_metrics\":{\"valid_emails\":1,\"invalid_emails\":2,\"unknown_emails\":3,"
          + "\"catch_all_emails\":4,\"pending_emails\":5},"
          + "\"validation_email_metrics\":{\"pending\":6,\"completed\":7,\"failed\":8,\"in_progress\":9},"
          + "\"billing_debit_transaction\":{\"id\":\"t-1\",\"credits\":\"12.50\"},"
          + "\"creation_date\":\"2026-11-01T10:00:00Z\",\"last_modification_date\":\"2026-11-01T10:00:01Z\","
          + "\"brand_new_field\":{\"x\":1}}";
  private static final String CSV = "email,status\na@example.com,VALID\nb@example.com,INVALID\n";

  private StubServer server;
  private StubServer linkHost;
  private EmailAwesomeClient client;
  private final List<Long> delays = Collections.synchronizedList(new ArrayList<>());

  @TempDir Path dir;

  @BeforeEach
  void setUp() {
    server = new StubServer();
    linkHost = new StubServer();
    client =
        EmailAwesomeClient.builder()
            .apiKey("ea_test_key_123")
            .baseUrl(server.baseUrl())
            .sleeper(delays::add)
            .jitter(() -> 0)
            .build();
  }

  @AfterEach
  void tearDown() {
    client.close();
    server.close();
    linkHost.close();
  }

  private static String boundary(StubServer.Captured c) {
    final String ct = c.headers.get("content-type");
    assertThat(ct).startsWith("multipart/form-data; boundary=");
    return ct.substring("multipart/form-data; boundary=".length());
  }

  /** One decoded multipart part. */
  private static final class Part {
    final String name;
    final String filename;
    final String content;

    Part(String name, String filename, String content) {
      this.name = name;
      this.filename = filename;
      this.content = content;
    }
  }

  /** Parses the body structurally; fails when the delimiters are not consistent with the boundary. */
  private static List<Part> parts(StubServer.Captured c) {
    final String b = boundary(c);
    assertThat(c.body).startsWith("--" + b + "\r\n");
    assertThat(c.body).endsWith("\r\n--" + b + "--\r\n");
    final String inner =
        c.body.substring(("--" + b + "\r\n").length(), c.body.length() - ("\r\n--" + b + "--\r\n").length());
    final List<Part> out = new ArrayList<>();
    for (final String raw : inner.split(java.util.regex.Pattern.quote("\r\n--" + b + "\r\n"), -1)) {
      final int split = raw.indexOf("\r\n\r\n");
      assertThat(split).isGreaterThan(0);
      final String head = raw.substring(0, split);
      final java.util.regex.Matcher name = java.util.regex.Pattern.compile("name=\"([^\"]*)\"").matcher(head);
      assertThat(name.find()).isTrue();
      final java.util.regex.Matcher fn = java.util.regex.Pattern.compile("filename=\"([^\"]*)\"").matcher(head);
      out.add(new Part(name.group(1), fn.find() ? fn.group(1) : null, raw.substring(split + 4)));
    }
    return out;
  }

  private static void assertParts(StubServer.Captured c, String filename, String content, String contactListId) {
    final List<Part> ps = parts(c);
    assertThat(ps).hasSize(contactListId == null ? 1 : 2);
    final Part file = ps.stream().filter(p -> p.name.equals("file")).findFirst().get();
    assertThat(file.filename).isEqualTo(filename);
    assertThat(file.content).isEqualTo(content);
    final List<Part> others = new ArrayList<>(ps);
    others.remove(file);
    if (contactListId == null) {
      assertThat(others).isEmpty();
    } else {
      assertThat(others.get(0).name).isEqualTo("contact_list_id");
      assertThat(others.get(0).filename).isNull();
      assertThat(others.get(0).content).isEqualTo(contactListId);
    }
  }

  private static String exportWire(String link) {
    return "{\"id\":\"e-1\",\"download_link\":\"" + link + "\"}";
  }

  // ---- upload ----

  @Test
  void uploadFromBytesSendsExactMultipartAndQuery() {
    server.enqueue(Reply.json(201, LIST_WIRE));
    final ValidationList out =
        client
            .lists()
            .upload(
                UploadListRequest.builder()
                    .file(CSV.getBytes(StandardCharsets.UTF_8), "emails.csv")
                    .contactListId("c-1")
                    .build());

    assertThat(server.requests()).hasSize(1);
    final StubServer.Captured c = server.requests().get(0);
    assertThat(c.method).isEqualTo("POST");
    assertThat(c.path).isEqualTo("/api/validations/lists_bulk?include_emails=false");
    assertThat(c.headers.get("x-api-key")).isEqualTo("ea_test_key_123");
    assertParts(c, "emails.csv", CSV, "c-1");
    assertThat(c.body).doesNotContain("with_headers");
    assertThat(out.getId()).isEqualTo("l-1");
    assertThat(out.getName()).isEqualTo("emails.csv");
    assertThat(out.getStatus()).isEqualTo(ValidationStatus.PENDING);
    assertThat(out.getTotalEmails()).isEqualTo(3);
    assertThat(out.getCreationDate()).isEqualTo("2026-11-01T10:00:00Z");
    assertThat(out.getLastModificationDate()).isEqualTo("2026-11-01T10:00:01Z");
    assertThat(out.raw()).containsEntry("id", "l-1");
  }

  @Test
  void uploadFromPathUsesTheFileNameAndOmitsContactListIdWhenAbsent() throws IOException {
    final Path file = dir.resolve("my list.csv");
    Files.write(file, CSV.getBytes(StandardCharsets.UTF_8));
    server.enqueue(Reply.json(201, LIST_WIRE));

    client.lists().upload(UploadListRequest.builder().file(file).build());

    final StubServer.Captured c = server.requests().get(0);
    assertParts(c, "my list.csv", CSV, null);
  }

  @Test
  void uploadFromInputStreamSendsTheStreamContent() {
    server.enqueue(Reply.json(201, LIST_WIRE));
    final InputStream in = new ByteArrayInputStream(CSV.getBytes(StandardCharsets.UTF_8));

    client.lists().upload(UploadListRequest.builder().file(in, "stream.csv").build());

    final StubServer.Captured c = server.requests().get(0);
    assertParts(c, "stream.csv", CSV, null);
  }

  @Test
  void uploadIsNeverRetriedOn429() {
    server.enqueue(Reply.json(429, "{\"message\":\"slow\"}"), Reply.json(201, LIST_WIRE));
    assertThatThrownBy(() -> upload()).isInstanceOf(ApiException.class);
    assertThat(server.requestCount()).isEqualTo(1);
    assertThat(delays).isEmpty();
  }

  @ParameterizedTest
  @ValueSource(ints = {500, 502, 503, 504})
  void upload5xxIsNeverRetriedAndOutcomeIsUnknown(int status) {
    server.enqueue(Reply.json(status, "{\"message\":\"x\"}"), Reply.json(201, LIST_WIRE));
    assertThatThrownBy(() -> upload())
        .isInstanceOfSatisfying(
            ServerException.class, e -> assertThat(e.outcomeUnknown()).isTrue());
    assertThat(server.requestCount()).isEqualTo(1);
    assertThat(delays).isEmpty();
  }

  @Test
  void uploadConnectionErrorIsNeverRetriedAndOutcomeIsUnknown() {
    server.enqueue(Reply.dropConnection(), Reply.json(201, LIST_WIRE));
    assertThatThrownBy(() -> upload())
        .isInstanceOfSatisfying(
            ConnectionException.class, e -> assertThat(e.outcomeUnknown()).isTrue());
    assertThat(server.requestCount()).isEqualTo(1);
  }

  @Test
  void a409MapsToDuplicateListUploadWithTheEarlierList() {
    server.enqueue(
        Reply.json(
            409,
            "{\"size\":1,\"uuid\":\"req-9\",\"errors\":[{\"code\":\"duplicate_list_upload\","
                + "\"message\":\"already uploaded\",\"id\":\"l-0\",\"name\":\"old.csv\","
                + "\"creation_date\":\"2026-10-01T09:00:00Z\"}]}"));
    assertThatThrownBy(() -> upload())
        .isInstanceOfSatisfying(
            DuplicateListUploadException.class,
            e -> {
              assertThat(e.httpStatus()).isEqualTo(409);
              assertThat(e.earlierListId()).isEqualTo("l-0");
              assertThat(e.earlierListName()).isEqualTo("old.csv");
              assertThat(e.earlierListCreationDate()).isEqualTo("2026-10-01T09:00:00Z");
              assertThat(e.codes()).containsExactly("duplicate_list_upload");
            });
    assertThat(server.requestCount()).isEqualTo(1);
  }

  private ValidationList upload() {
    return client
        .lists()
        .upload(UploadListRequest.builder().file(CSV.getBytes(StandardCharsets.UTF_8), "a.csv").build());
  }

  // ---- get ----

  @Test
  void getReturnsDetailsWithMetricsBillingRawAndToleratesUnknownFields() {
    server.enqueue(Reply.json(200, DETAILS_WIRE));
    final ValidationListDetails d = client.lists().get("l-1");

    final StubServer.Captured c = server.requests().get(0);
    assertThat(c.method).isEqualTo("GET");
    assertThat(c.path).isEqualTo("/api/validations/lists/l-1");
    assertThat(d.getId()).isEqualTo("l-1");
    assertThat(d.getName()).isEqualTo("emails.csv");
    assertThat(d.getStatus()).isEqualTo(ValidationStatus.IN_PROGRESS);
    assertThat(d.getProgress()).isEqualTo(42.5);
    assertThat(d.getEmailMetrics().getValidEmails()).isEqualTo(1);
    assertThat(d.getEmailMetrics().getInvalidEmails()).isEqualTo(2);
    assertThat(d.getEmailMetrics().getUnknownEmails()).isEqualTo(3);
    assertThat(d.getEmailMetrics().getCatchAllEmails()).isEqualTo(4);
    assertThat(d.getEmailMetrics().getPendingEmails()).isEqualTo(5);
    assertThat(d.getValidationEmailMetrics().getPending()).isEqualTo(6);
    assertThat(d.getValidationEmailMetrics().getCompleted()).isEqualTo(7);
    assertThat(d.getValidationEmailMetrics().getFailed()).isEqualTo(8);
    assertThat(d.getValidationEmailMetrics().getInProgress()).isEqualTo(9);
    assertThat(d.getBillingDebitTransaction().getId()).isEqualTo("t-1");
    assertThat(d.getBillingDebitTransaction().getCredits()).isEqualTo("12.50");
    assertThat(d.getCreationDate()).isEqualTo("2026-11-01T10:00:00Z");
    assertThat(d.getLastModificationDate()).isEqualTo("2026-11-01T10:00:01Z");
    assertThat(d.raw()).containsKey("brand_new_field");
  }

  @Test
  void getBillingDebitTransactionIsNullWhenNullOrAbsent() {
    server.enqueue(
        Reply.json(200, "{\"id\":\"l-1\",\"status\":\"PENDING\",\"billing_debit_transaction\":null}"),
        Reply.json(200, "{\"id\":\"l-2\",\"status\":\"PENDING\"}"));
    assertThat(client.lists().get("l-1").getBillingDebitTransaction()).isNull();
    assertThat(client.lists().get("l-2").getBillingDebitTransaction()).isNull();
  }

  @Test
  void getIsRetriedOn503AndA404MapsToNotFound() {
    server.enqueue(Reply.json(503, "{}"), Reply.json(200, DETAILS_WIRE));
    assertThat(client.lists().get("l-1").getId()).isEqualTo("l-1");
    assertThat(server.requestCount()).isEqualTo(2);
    assertThat(delays).hasSize(1);

    server.enqueue(Reply.json(404, "{\"message\":\"nope\"}"));
    assertThatThrownBy(() -> client.lists().get("zzz")).isInstanceOf(NotFoundException.class);
  }

  // ---- exportLink ----

  @Test
  void exportLinkSendsRepeatedStatusParamsInOrder() {
    server.enqueue(Reply.json(201, exportWire("https://files.example.com/x")));
    final ListExport out =
        client
            .lists()
            .exportLink("l-1", new LinkedHashSet<>(Arrays.asList(EmailAddressStatus.VALID, EmailAddressStatus.CATCH_ALL)));

    final StubServer.Captured c = server.requests().get(0);
    assertThat(c.method).isEqualTo("POST");
    assertThat(c.path).startsWith("/api/validations/lists/l-1/export?");
    assertThat(c.path.substring(c.path.indexOf('?') + 1).split("&"))
        .containsExactlyInAnyOrder("status=VALID", "status=CATCH_ALL");
    assertThat(out.getId()).isEqualTo("e-1");
    assertThat(out.getDownloadLink()).isEqualTo("https://files.example.com/x");
  }

  @Test
  void exportLinkWithNoStatusesHasNoQuery() {
    server.enqueue(Reply.json(201, exportWire("https://files.example.com/x")),
        Reply.json(201, exportWire("https://files.example.com/x")));
    client.lists().exportLink("l-1", null);
    client.lists().exportLink("l-1", Collections.<EmailAddressStatus>emptySet());
    assertThat(server.requests().get(0).path).isEqualTo("/api/validations/lists/l-1/export");
    assertThat(server.requests().get(1).path).isEqualTo("/api/validations/lists/l-1/export");
  }

  @ParameterizedTest
  @ValueSource(ints = {429, 502, 503, 504})
  void exportLinkIsRetriedAsSafe(int status) {
    server.enqueue(Reply.json(status, "{}"), Reply.json(201, exportWire("https://files.example.com/x")));
    assertThat(client.lists().exportLink("l-1", null).getId()).isEqualTo("e-1");
    assertThat(server.requestCount()).isEqualTo(2);
    assertThat(delays).hasSize(1);
  }

  @Test
  void exportLink500IsNotRetried() {
    server.enqueue(Reply.json(500, "{}"), Reply.json(201, exportWire("https://files.example.com/x")));
    assertThatThrownBy(() -> client.lists().exportLink("l-1", null)).isInstanceOf(ServerException.class);
    assertThat(server.requestCount()).isEqualTo(1);
    assertThat(delays).isEmpty();
  }

  @Test
  void uploadTimeoutIsNeverRetriedAndOutcomeIsUnknown() {
    server.enqueue(Reply.json(201, LIST_WIRE).delay(1500), Reply.json(201, LIST_WIRE));
    try (EmailAwesomeClient quick =
        EmailAwesomeClient.builder()
            .apiKey("ea_test_key_123")
            .baseUrl(server.baseUrl())
            .timeout(java.time.Duration.ofMillis(200))
            .sleeper(delays::add)
            .jitter(() -> 0)
            .build()) {
      assertThatThrownBy(
              () ->
                  quick
                      .lists()
                      .upload(
                          UploadListRequest.builder()
                              .file(CSV.getBytes(StandardCharsets.UTF_8), "a.csv")
                              .build()))
          .isInstanceOfSatisfying(
              com.emailawesome.sdk.errors.TimeoutException.class,
              e -> assertThat(e.outcomeUnknown()).isTrue());
      assertThat(server.requestCount()).isEqualTo(1);
      assertThat(delays).isEmpty();
    }
  }

  // ---- download ----

  @Test
  void downloadToPathStreamsTheCsvAndSendsNoAuthToTheLinkHost() throws IOException {
    server.enqueue(Reply.json(201, exportWire(linkHost.baseUrl() + "/files/r.csv?sig=abc")));
    linkHost.enqueue(new Reply(200, CSV).header("Content-Type", "text/csv"));
    final Path dest = dir.resolve("out.csv");

    client.lists().download("l-1", dest, new LinkedHashSet<>(Collections.singleton(EmailAddressStatus.VALID)));

    assertThat(server.requests()).hasSize(1);
    assertThat(server.requests().get(0).path)
        .isEqualTo("/api/validations/lists/l-1/export?status=VALID");
    assertThat(linkHost.requests()).hasSize(1);
    final StubServer.Captured g = linkHost.requests().get(0);
    assertThat(g.method).isEqualTo("GET");
    assertThat(g.path).isEqualTo("/files/r.csv?sig=abc");
    assertThat(g.headers).doesNotContainKeys("x-api-key", "authorization", "cookie");
    assertThat(new String(Files.readAllBytes(dest), StandardCharsets.UTF_8)).isEqualTo(CSV);
  }

  @Test
  void downloadToOutputStreamWritesTheBytesFlushesAndDoesNotClose() throws IOException {
    server.enqueue(Reply.json(201, exportWire(linkHost.baseUrl() + "/f")));
    linkHost.enqueue(new Reply(200, CSV));
    final boolean[] closed = {false};
    final ByteArrayOutputStream sink =
        new ByteArrayOutputStream() {
          @Override
          public void close() throws IOException {
            closed[0] = true;
            super.close();
          }
        };

    client.lists().download("l-1", (OutputStream) sink, null);

    assertThat(new String(sink.toByteArray(), StandardCharsets.UTF_8)).isEqualTo(CSV);
    assertThat(closed[0]).isFalse();
    assertThat(server.requests().get(0).path).isEqualTo("/api/validations/lists/l-1/export");
  }

  @Test
  void downloadRetriesTheExportLinkAndTheLinkGetAsSafe() throws IOException {
    server.enqueue(Reply.json(503, "{}"), Reply.json(201, exportWire(linkHost.baseUrl() + "/f")));
    linkHost.enqueue(Reply.text(503, "later"), new Reply(200, CSV));
    final Path dest = dir.resolve("retry.csv");

    client.lists().download("l-1", dest, null);

    assertThat(server.requestCount()).isEqualTo(2);
    assertThat(linkHost.requestCount()).isEqualTo(2);
    assertThat(delays).hasSize(2);
    assertThat(new String(Files.readAllBytes(dest), StandardCharsets.UTF_8)).isEqualTo(CSV);
  }

  @Test
  void downloadDoesNotFollowRedirectsAndLeavesNoFile() {
    final StubServer elsewhere = new StubServer();
    try {
      server.enqueue(Reply.json(201, exportWire(linkHost.baseUrl() + "/f")));
      linkHost.enqueue(new Reply(302, "").header("Location", elsewhere.baseUrl() + "/steal"));
      final Path dest = dir.resolve("redirect.csv");

      assertThatThrownBy(() -> client.lists().download("l-1", dest, null))
          .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.httpStatus()).isEqualTo(302));

      assertThat(linkHost.requestCount()).isEqualTo(1);
      assertThat(elsewhere.requestCount()).isZero();
      assertThat(dest).doesNotExist();
    } finally {
      elsewhere.close();
    }
  }

  @Test
  void downloadOfA403FromTheLinkHostFailsAndLeavesNoFile() {
    server.enqueue(Reply.json(201, exportWire(linkHost.baseUrl() + "/f")));
    linkHost.enqueue(Reply.text(403, "expired"));
    final Path dest = dir.resolve("expired.csv");

    assertThatThrownBy(() -> client.lists().download("l-1", dest, null))
        .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.httpStatus()).isEqualTo(403));
    assertThat(dest).doesNotExist();
  }

  @Test
  void aMidStreamFailureRemovesThePartialFileTheSdkCreated() throws Exception {
    try (ServerSocket truncating = new ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress())) {
      final Thread t =
          new Thread(
              () -> {
                try (Socket s = truncating.accept()) {
                  final InputStream in = s.getInputStream();
                  final byte[] buf = new byte[4096];
                  int n = in.read(buf);
                  while (n > 0 && !new String(buf, 0, n, StandardCharsets.ISO_8859_1).contains("\r\n\r\n")) {
                    n = in.read(buf);
                  }
                  final OutputStream o = s.getOutputStream();
                  o.write(
                      ("HTTP/1.1 200 OK\r\nContent-Type: text/csv\r\nContent-Length: 100000\r\n\r\n"
                              + "email,status\na@example.com,VALID\n")
                          .getBytes(StandardCharsets.ISO_8859_1));
                  o.flush();
                } catch (IOException ignored) {
                  // the test only needs the connection to end early
                }
              });
      t.start();
      server.enqueue(
          Reply.json(201, exportWire("http://127.0.0.1:" + truncating.getLocalPort() + "/f")));
      final Path dest = dir.resolve("partial.csv");

      assertThatThrownBy(() -> client.lists().download("l-1", dest, null))
          .isInstanceOf(ConnectionException.class);

      t.join(5000);
      assertThat(dest).doesNotExist();
    }
  }

  @Test
  void aPreExistingDestinationIsNotDeletedAndIsUnchangedWhenTheLinkIsRejected() throws IOException {
    server.enqueue(Reply.json(201, exportWire(linkHost.baseUrl() + "/f")));
    linkHost.enqueue(Reply.text(403, "expired"));
    final Path dest = dir.resolve("existing.csv");
    Files.write(dest, "old content".getBytes(StandardCharsets.UTF_8));

    assertThatThrownBy(() -> client.lists().download("l-1", dest, null)).isInstanceOf(ApiException.class);

    assertThat(new String(Files.readAllBytes(dest), StandardCharsets.UTF_8)).isEqualTo("old content");
  }

  @Test
  void aPreExistingDestinationIsNotDeletedAfterAMidStreamFailure() throws Exception {
    try (ServerSocket truncating = new ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress())) {
      final Thread t =
          new Thread(
              () -> {
                try (Socket s = truncating.accept()) {
                  final InputStream in = s.getInputStream();
                  final byte[] buf = new byte[4096];
                  int n = in.read(buf);
                  while (n > 0 && !new String(buf, 0, n, StandardCharsets.ISO_8859_1).contains("\r\n\r\n")) {
                    n = in.read(buf);
                  }
                  final OutputStream o = s.getOutputStream();
                  o.write("HTTP/1.1 200 OK\r\nContent-Length: 100000\r\n\r\nemail\n".getBytes(StandardCharsets.ISO_8859_1));
                  o.flush();
                } catch (IOException ignored) {
                  // connection ends early on purpose
                }
              });
      t.start();
      server.enqueue(Reply.json(201, exportWire("http://127.0.0.1:" + truncating.getLocalPort() + "/f")));
      final Path dest = dir.resolve("existing2.csv");
      Files.write(dest, "old content".getBytes(StandardCharsets.UTF_8));

      assertThatThrownBy(() -> client.lists().download("l-1", dest, null)).isInstanceOf(ConnectionException.class);

      t.join(5000);
      assertThat(dest).exists();
    }
  }

  // ---- single-use multipart ----

  @Test
  void uploadNeverClosesACallerProvidedStream() {
    server.enqueue(Reply.json(201, LIST_WIRE));
    final AtomicBoolean closed = new AtomicBoolean();
    final InputStream in =
        new ByteArrayInputStream(CSV.getBytes(StandardCharsets.UTF_8)) {
          @Override
          public void close() {
            closed.set(true);
          }
        };

    client.lists().upload(UploadListRequest.builder().file(in, "stream.csv").build());

    assertThat(closed).isFalse();
  }

  @Test
  void reusingAStreamBackedRequestIsRejectedLocallyAsBadRequest() {
    server.enqueue(Reply.json(201, LIST_WIRE), Reply.json(201, LIST_WIRE));
    final UploadListRequest request =
        UploadListRequest.builder()
            .file(new ByteArrayInputStream(CSV.getBytes(StandardCharsets.UTF_8)), "stream.csv")
            .build();
    client.lists().upload(request);

    assertThatThrownBy(() -> client.lists().upload(request))
        .isInstanceOf(BadRequestException.class);

    assertThat(server.requestCount()).isEqualTo(1);
  }

  @Test
  void aSecondSubscriptionToTheMultipartPublisherFailsInsteadOfSendingATruncatedBody() {
    final com.emailawesome.sdk.internal.Multipart multipart =
        new com.emailawesome.sdk.internal.Multipart();
    multipart.file(
        "file", "a.csv", "text/csv", new ByteArrayInputStream(CSV.getBytes(StandardCharsets.UTF_8)));
    final HttpRequest.BodyPublisher publisher = multipart.publisher();
    drain(publisher); // first subscription consumes the content

    final AtomicReference<Throwable> error = new AtomicReference<>();
    final AtomicBoolean completed = new AtomicBoolean();
    final java.util.concurrent.atomic.AtomicInteger bytes =
        new java.util.concurrent.atomic.AtomicInteger();
    try {
      publisher.subscribe(subscriber(bytes, error, completed));
    } catch (RuntimeException e) {
      error.set(e);
    }

    assertThat(completed).as("a truncated body must not complete").isFalse();
    assertThat(error.get()).as("second subscription must fail").isNotNull();
  }

  private static void drain(HttpRequest.BodyPublisher publisher) {
    publisher.subscribe(
        subscriber(
            new java.util.concurrent.atomic.AtomicInteger(),
            new AtomicReference<>(),
            new AtomicBoolean()));
  }

  private static Flow.Subscriber<ByteBuffer> subscriber(
      java.util.concurrent.atomic.AtomicInteger bytes,
      AtomicReference<Throwable> error,
      AtomicBoolean completed) {
    return new Flow.Subscriber<ByteBuffer>() {
      @Override
      public void onSubscribe(Flow.Subscription s) {
        s.request(Long.MAX_VALUE);
      }

      @Override
      public void onNext(ByteBuffer item) {
        bytes.addAndGet(item.remaining());
      }

      @Override
      public void onError(Throwable t) {
        error.set(t);
      }

      @Override
      public void onComplete() {
        completed.set(true);
      }
    };
  }
}
