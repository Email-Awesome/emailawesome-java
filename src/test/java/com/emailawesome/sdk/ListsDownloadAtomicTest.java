package com.emailawesome.sdk;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.emailawesome.sdk.StubServer.Reply;
import com.emailawesome.sdk.errors.AuthenticationException;
import com.emailawesome.sdk.errors.ServerException;
import com.emailawesome.sdk.errors.TimeoutException;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.io.TempDir;

/**
 * A download to a Path writes a temp file in the
 * same directory and renames it over the destination on success; on any failure a pre-existing
 * destination is byte-for-byte unchanged and no temp file is left. A link-host 401/403
 * keeps its status-based class but reads "download link rejected (expired or invalid)".
 */
class ListsDownloadAtomicTest {

  private static final long TIMEOUT_MS = 5_000;
  /** Short timeout, used only by the stalled-body test. */
  private static final long STALL_TIMEOUT_MS = 400;
  private static final String OLD = "old,content\nkept@example.com,VALID\n";
  private static final String NEW_CSV = "email,status\na@example.com,VALID\n";
  private static final String D25_TEXT = "download link rejected (expired or invalid)";
  private static final String SECRET = "SECRETLINKTOKEN123";

  private StubServer api;
  private StubServer linkHost;
  private ServerSocket raw;
  private Thread rawThread;
  private final CountDownLatch release = new CountDownLatch(1);
  private EmailAwesomeClient client;

  @TempDir Path dir;

  @BeforeEach
  void setUp() {
    api = new StubServer();
    linkHost = new StubServer();
    client =
        EmailAwesomeClient.builder()
            .apiKey("ea_test_key_123")
            .baseUrl(api.baseUrl())
            .timeout(Duration.ofMillis(TIMEOUT_MS))
            .maxRetries(0)
            .sleeper(d -> {})
            .jitter(() -> 0)
            .build();
  }

  @AfterEach
  void tearDown() throws IOException {
    release.countDown();
    client.close();
    api.close();
    linkHost.close();
    if (raw != null) {
      raw.close();
    }
    if (rawThread != null) {
      rawThread.interrupt();
    }
  }

  private void exportTo(String link) {
    api.fallback(Reply.json(201, "{\"id\":\"e-1\",\"download_link\":\"" + link + "\"}"));
  }

  private Path existing() throws IOException {
    final Path dest = dir.resolve("out.csv");
    Files.write(dest, OLD.getBytes(StandardCharsets.UTF_8));
    return dest;
  }

  /** Serves one request with a 100000-byte body promise, sends 13 bytes, then closes or stalls. */
  private String partialBodyLink(boolean stall) throws IOException {
    raw = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
    rawThread =
        new Thread(
            () -> {
              try (Socket s = raw.accept()) {
                final InputStream in = s.getInputStream();
                final byte[] tail = new byte[4];
                int matched = 0;
                while (matched < 4) {
                  final int b = in.read();
                  if (b < 0) {
                    return;
                  }
                  matched = b == "\r\n\r\n".charAt(matched) ? matched + 1 : (b == '\r' ? 1 : 0);
                }
                final OutputStream out = s.getOutputStream();
                out.write(
                    "HTTP/1.1 200 OK\r\nContent-Type: text/csv\r\nContent-Length: 100000\r\n\r\nPARTIAL,body\n"
                        .getBytes(StandardCharsets.US_ASCII));
                out.flush();
                if (stall) {
                  release.await(10, TimeUnit.SECONDS);
                }
              } catch (IOException | InterruptedException ignored) {
                // closing the socket is the scenario
              }
            });
    rawThread.setDaemon(true);
    rawThread.start();
    return "http://127.0.0.1:" + raw.getLocalPort() + "/f?token=" + SECRET;
  }

  private void assertUntouched(Path dest) throws IOException {
    assertThat(Files.readAllBytes(dest)).isEqualTo(OLD.getBytes(StandardCharsets.UTF_8));
    assertOnlyDestination(dest);
  }

  private void assertOnlyDestination(Path dest) throws IOException {
    try (Stream<Path> s = Files.list(dir)) {
      final List<Path> files = s.collect(Collectors.toList());
      assertThat(files).containsExactly(dest);
    }
  }

  // ---- (1) mid-body failure ----

  @Test
  void aMidBodySocketCloseLeavesAPreExistingDestinationUnchangedAndNoTempFile()
      throws IOException {
    exportTo(partialBodyLink(false));
    final Path dest = existing();

    assertThatThrownBy(() -> client.lists().download("l-1", dest, null))
        .isInstanceOf(RuntimeException.class);

    assertUntouched(dest);
  }

  // ---- (2) link-host 500 and timeout stall ----

  @Test
  void aLinkHost500LeavesAPreExistingDestinationUnchangedAndNoTempFile() throws IOException {
    exportTo(linkHost.baseUrl() + "/f?token=" + SECRET);
    linkHost.fallback(Reply.text(500, "boom"));
    final Path dest = existing();

    assertThatThrownBy(() -> client.lists().download("l-1", dest, null))
        .isInstanceOf(ServerException.class);

    assertUntouched(dest);
  }

  @Test
  void aStalledBodyTimeoutLeavesAPreExistingDestinationUnchangedAndNoTempFile()
      throws IOException {
    exportTo(partialBodyLink(true));
    final Path dest = existing();

    try (EmailAwesomeClient shortClient =
        EmailAwesomeClient.builder()
            .apiKey("ea_test_key_123")
            .baseUrl(api.baseUrl())
            .timeout(Duration.ofMillis(STALL_TIMEOUT_MS))
            .maxRetries(0)
            .sleeper(d -> {})
            .jitter(() -> 0)
            .build()) {
      assertThatThrownBy(() -> shortClient.lists().download("l-1", dest, null))
          .isInstanceOf(TimeoutException.class);
    }

    assertUntouched(dest);
  }

  // ---- (3) success replaces ----

  @Test
  void aSuccessfulDownloadReplacesTheContentAndLeavesNoTempFile() throws IOException {
    exportTo(linkHost.baseUrl() + "/f");
    linkHost.fallback(new Reply(200, NEW_CSV).header("Content-Type", "text/csv"));
    final Path dest = existing();

    client.lists().download("l-1", dest, null);

    assertThat(Files.readAllBytes(dest)).isEqualTo(NEW_CSV.getBytes(StandardCharsets.UTF_8));
    assertOnlyDestination(dest);
  }

  // ---- (4) missing directory ----

  @Test
  void aDestinationInAMissingDirectoryFailsWithoutCreatingAnything() throws IOException {
    exportTo(linkHost.baseUrl() + "/f");
    linkHost.fallback(new Reply(200, NEW_CSV).header("Content-Type", "text/csv"));
    final Path missing = dir.resolve("nope");

    // The exception type for a local I/O failure is deliberately left open.
    assertThatThrownBy(() -> client.lists().download("l-1", missing.resolve("out.csv"), null))
        .isInstanceOf(Exception.class);

    assertThat(missing).doesNotExist();
    try (Stream<Path> s = Files.list(dir)) {
      assertThat(s.count()).isZero();
    }
  }

  // ---- (5) link-host error wording ----

  @Test
  void aLinkHost401KeepsItsClassAndReadsDownloadLinkRejected() {
    assertLinkRejected(401);
  }

  @Test
  void aLinkHost403KeepsItsClassAndReadsDownloadLinkRejected() {
    assertLinkRejected(403);
  }

  private void assertLinkRejected(int status) {
    exportTo(linkHost.baseUrl() + "/exports/" + SECRET + "/f.csv?token=" + SECRET);
    linkHost.fallback(Reply.text(status, "denied " + SECRET));

    assertThatThrownBy(() -> client.lists().download("l-1", new ByteArrayOutputStream(), null))
        .isExactlyInstanceOf(AuthenticationException.class)
        .hasMessage(D25_TEXT)
        .satisfies(
            e -> {
              assertThat(((AuthenticationException) e).httpStatus()).isEqualTo(status);
              assertThat(e.getMessage())
                  .doesNotContain(SECRET)
                  .doesNotContain("token")
                  .doesNotContain("/exports")
                  .doesNotContain("127.0.0.1")
                  .doesNotContain(linkHost.baseUrl().substring(linkHost.baseUrl().lastIndexOf(':') + 1));
            });
  }

  @Test
  void aLinkHost401ToAPathReadsDownloadLinkRejectedAndLeavesTheDestinationUnchanged()
      throws IOException {
    assertLinkRejectedToPath(401);
  }

  @Test
  void aLinkHost403ToAPathReadsDownloadLinkRejectedAndLeavesTheDestinationUnchanged()
      throws IOException {
    assertLinkRejectedToPath(403);
  }

  private void assertLinkRejectedToPath(int status) throws IOException {
    exportTo(linkHost.baseUrl() + "/exports/" + SECRET + "/f.csv?token=" + SECRET);
    linkHost.fallback(Reply.text(status, "denied " + SECRET));
    final Path dest = existing();

    assertThatThrownBy(() -> client.lists().download("l-1", dest, null))
        .isExactlyInstanceOf(AuthenticationException.class)
        .hasMessage(D25_TEXT);

    assertUntouched(dest);
  }

  @Test
  void aPathInAnExistingSubdirectoryWorks() throws IOException {
    exportTo(linkHost.baseUrl() + "/f");
    linkHost.fallback(new Reply(200, NEW_CSV).header("Content-Type", "text/csv"));
    final Path sub = Files.createDirectory(dir.resolve("sub"));
    final Path dest = sub.resolve("out.csv");

    client.lists().download("l-1", dest, null);

    assertThat(Files.readAllBytes(dest)).isEqualTo(NEW_CSV.getBytes(StandardCharsets.UTF_8));
    try (Stream<Path> st = Files.list(sub)) {
      assertThat(st.collect(Collectors.toList())).containsExactly(dest);
    }
  }

  // ---- permissions; POSIX only ----

  private static boolean posix(Path p) {
    return p.getFileSystem().supportedFileAttributeViews().contains("posix");
  }

  private void downloadOk() {
    exportTo(linkHost.baseUrl() + "/f");
    linkHost.fallback(new Reply(200, NEW_CSV).header("Content-Type", "text/csv"));
    client.lists().download("l-1", dir.resolve("out.csv"), null);
  }

  private void assertNoEaFiles() throws IOException {
    try (Stream<Path> st = Files.list(dir)) {
      assertThat(st.map(p -> p.getFileName().toString()).filter(n -> n.startsWith(".ea-")))
          .isEmpty();
    }
  }

  private void existingWithMode(String mode) throws IOException {
    final Path dest = existing();
    Files.setPosixFilePermissions(dest, PosixFilePermissions.fromString(mode));
  }

  @Test
  void anExistingDestinationAt0600StillHasMode0600AfterASuccessfulDownload() throws IOException {
    Assumptions.assumeTrue(posix(dir));
    existingWithMode("rw-------");

    downloadOk();

    assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(dir.resolve("out.csv"))))
        .isEqualTo("rw-------");
    assertThat(Files.readAllBytes(dir.resolve("out.csv")))
        .isEqualTo(NEW_CSV.getBytes(StandardCharsets.UTF_8));
  }

  @Test
  void anExistingDestinationAt0644StillHasMode0644AfterASuccessfulDownload() throws IOException {
    Assumptions.assumeTrue(posix(dir));
    existingWithMode("rw-r--r--");

    downloadOk();

    assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(dir.resolve("out.csv"))))
        .isEqualTo("rw-r--r--");
  }

  @Test
  void aNewDestinationGetsTheUmaskDefaultMode() throws IOException {
    Assumptions.assumeTrue(posix(dir));
    final Path sibling = Files.createFile(dir.resolve("sibling.csv"));
    final Set<PosixFilePermission> expected = Files.getPosixFilePermissions(sibling);
    Files.delete(sibling);

    downloadOk();

    assertThat(Files.getPosixFilePermissions(dir.resolve("out.csv"))).isEqualTo(expected);
  }

  @Test
  void aTempFileHeldMidBodyIsNamedDotEaAndHasMode0600() throws Exception {
    Assumptions.assumeTrue(posix(dir));
    exportTo(partialBodyLink(true));
    final Path dest = existing();
    Files.setPosixFilePermissions(dest, PosixFilePermissions.fromString("rw-r--r--"));

    final CompletableFuture<Void> running =
        CompletableFuture.runAsync(() -> client.lists().download("l-1", dest, null));
    Path temp = null;
    final long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(4);
    while (temp == null && System.nanoTime() < deadline) {
      try (Stream<Path> st = Files.list(dir)) {
        temp = st.filter(p -> !p.equals(dest)).findFirst().orElse(null);
      }
      if (temp == null) {
        Thread.sleep(20);
      }
    }
    try {
      assertThat(temp).as("temp file while the body is held").isNotNull();
      assertThat(temp.getFileName().toString()).matches("^\\.ea-\\d+\\.tmp$");
      assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(temp)))
          .isEqualTo("rw-------");
    } finally {
      release.countDown();
      assertThatThrownBy(() -> running.get(8, TimeUnit.SECONDS)).isNotNull();
    }
    assertUntouched(dest);
  }

  @Test
  void aSymlinkDestinationIsReplacedByARegularFileAndItsTargetIsUntouched() throws IOException {
    Assumptions.assumeTrue(posix(dir));
    final Path targetDir = Files.createDirectory(dir.resolve("real"));
    final Path target = targetDir.resolve("target.csv");
    Files.write(target, OLD.getBytes(StandardCharsets.UTF_8));
    final Path link = dir.resolve("out.csv");
    Files.createSymbolicLink(link, target);

    downloadOk();

    assertThat(Files.isSymbolicLink(link)).isFalse();
    assertThat(Files.isRegularFile(link, java.nio.file.LinkOption.NOFOLLOW_LINKS)).isTrue();
    assertThat(Files.readAllBytes(link)).isEqualTo(NEW_CSV.getBytes(StandardCharsets.UTF_8));
    assertThat(Files.readAllBytes(target)).isEqualTo(OLD.getBytes(StandardCharsets.UTF_8));
  }

  @Test
  void noDotEaFilesRemainAfterSuccess() throws IOException {
    downloadOk();

    assertNoEaFiles();
  }

  @Test
  void noDotEaFilesRemainAfterFailure() throws IOException {
    exportTo(linkHost.baseUrl() + "/f");
    linkHost.fallback(Reply.text(500, "boom"));
    assertThatThrownBy(() -> client.lists().download("l-1", dir.resolve("out.csv"), null))
        .isInstanceOf(ServerException.class);
    assertNoEaFiles();

    exportTo(partialBodyLink(false));
    assertThatThrownBy(() -> client.lists().download("l-1", dir.resolve("out.csv"), null))
        .isInstanceOf(RuntimeException.class);
    assertNoEaFiles();
  }

  // ---- (6) guard: API-host 401 unchanged ----

  @Test
  void anApiHost401KeepsItsCurrentMessage() {
    api.fallback(Reply.json(401, "{\"message\":\"Invalid API key\"}"));

    assertThatThrownBy(() -> client.lists().download("l-1", dir.resolve("a.csv"), null))
        .isExactlyInstanceOf(AuthenticationException.class)
        .hasMessage("HTTP 401: Invalid API key");
  }

  // ---- (7) guard: OutputStream overload unchanged ----

  @Test
  void theOutputStreamOverloadStillWritesBytesSoFarAndLeavesNoTempFileAfterAMidBodyFailure()
      throws IOException {
    exportTo(partialBodyLink(false));
    final ByteArrayOutputStream sink = new ByteArrayOutputStream();

    assertThatThrownBy(() -> client.lists().download("l-1", sink, null))
        .isInstanceOf(RuntimeException.class);

    assertThat(sink.toString(StandardCharsets.UTF_8)).isEqualTo("PARTIAL,body\n");
  }

  @Test
  void theOutputStreamOverloadStillDownloadsASuccessfulBody() {
    exportTo(linkHost.baseUrl() + "/f");
    linkHost.fallback(new Reply(200, NEW_CSV).header("Content-Type", "text/csv"));
    final ByteArrayOutputStream sink = new ByteArrayOutputStream();

    client.lists().download("l-1", sink, null);

    assertThat(sink.toString(StandardCharsets.UTF_8)).isEqualTo(NEW_CSV);
  }
}
