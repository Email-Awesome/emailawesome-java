package com.emailawesome.sdk;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.emailawesome.sdk.errors.ConnectionException;

import com.emailawesome.sdk.StubServer.Reply;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.Authenticator;
import java.net.CookieHandler;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.PushPromiseHandler;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSession;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessMode;
import java.nio.file.CopyOption;
import java.nio.file.DirectoryStream;
import java.nio.file.FileStore;
import java.nio.file.FileSystem;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.nio.file.WatchEvent;
import java.nio.file.WatchKey;
import java.nio.file.WatchService;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.FileAttributeView;
import java.nio.file.attribute.UserPrincipalLookupService;
import java.nio.file.spi.FileSystemProvider;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Contract: "the SDK removes a partially written file it
 * created". When the copy succeeds but closing the destination stream throws (deferred write-back
 * error on a network file system), the SDK must still remove the file it created, and must never
 * delete a pre-existing destination.
 *
 * <p>The failure is injected with a test-only FileSystemProvider whose output streams write every
 * byte to the real file and then throw from close().
 */
class ListsDownloadCloseFailureTest {

  private static final String CSV = "email,status\na@example.com,VALID\n";

  private StubServer server;
  private StubServer linkHost;
  private EmailAwesomeClient client;

  @TempDir Path dir;

  @BeforeEach
  void setUp() {
    server = new StubServer();
    linkHost = new StubServer();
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
    linkHost.close();
  }

  private void enqueueDownload() {
    server.enqueue(
        Reply.json(201, "{\"id\":\"e-1\",\"download_link\":\"" + linkHost.baseUrl() + "/f\"}"));
    linkHost.enqueue(new Reply(200, CSV).header("Content-Type", "text/csv"));
  }

  @Test
  void aCloseFailureAfterASuccessfulCopyRemovesTheFileTheSdkCreated() {
    enqueueDownload();
    final Path real = dir.resolve("created.csv");
    final Path faulty = new FaultFs(dir.getFileSystem()).wrap(real);

    assertThatThrownBy(() -> client.lists().download("l-1", faulty, null))
        .isInstanceOf(UncheckedIOException.class);

    assertThat(real).doesNotExist();
  }

  @Test
  void aCloseFailureDoesNotDeleteAPreExistingDestination() throws IOException {
    enqueueDownload();
    final Path real = dir.resolve("existing.csv");
    Files.write(real, "old content".getBytes(StandardCharsets.UTF_8));
    final Path faulty = new FaultFs(dir.getFileSystem()).wrap(real);

    assertThatThrownBy(() -> client.lists().download("l-1", faulty, null))
        .isInstanceOf(UncheckedIOException.class);

    assertThat(real).exists();
  }

  // ---- download robustness ----

  /** Output stream that fails every write and records whether the SDK closed it. */
  private static final class FailingWriteStream extends OutputStream {
    final AtomicBoolean closed = new AtomicBoolean();

    @Override
    public void write(int b) throws IOException {
      throw new IOException("disk full");
    }

    @Override
    public void write(byte[] b, int off, int len) throws IOException {
      throw new IOException("disk full");
    }

    @Override
    public void close() {
      closed.set(true);
    }
  }

  @Test
  void aStreamDownloadNeverClosesTheCallersStreamAndKeepsTheOriginalErrorWhenResponseCloseFails() {
    enqueueDownload();
    failResponseClose(() -> new IOException("response close failed"));
    final FailingWriteStream out = new FailingWriteStream();

    assertThatThrownBy(() -> client.lists().download("l-1", out, null))
        .isInstanceOf(UncheckedIOException.class)
        .hasMessageContaining("could not be written")
        .satisfies(
            t ->
                assertThat(t.getSuppressed())
                    .anyMatch(
                        x -> x instanceof IOException && "response close failed".equals(x.getMessage())));

    assertThat(out.closed).isFalse();
  }

  @Test
  void aRuntimeFailureClosingTheResponseIsSuppressedNotMaskingTheOriginalError() {
    enqueueDownload();
    failResponseClose(() -> new IllegalStateException("boom on close"));
    final FailingWriteStream out = new FailingWriteStream();

    assertThatThrownBy(() -> client.lists().download("l-1", out, null))
        .isInstanceOf(UncheckedIOException.class)
        .satisfies(
            t ->
                assertThat(t.getSuppressed())
                    .anyMatch(x -> x instanceof IllegalStateException));

    assertThat(out.closed).isFalse();
  }

  @Test
  void aSuccessfulStreamDownloadLeavesTheCallersStreamOpen() {
    enqueueDownload();
    final boolean[] closed = new boolean[1];
    final ByteArrayOutputStream out =
        new ByteArrayOutputStream() {
          @Override
          public void close() {
            closed[0] = true;
          }
        };

    client.lists().download("l-1", out, null);

    assertThat(out.toString(StandardCharsets.UTF_8)).isEqualTo(CSV);
    assertThat(closed[0]).isFalse();
  }

  @Test
  void aFailedDeleteOfTheTempFileIsAddedAsSuppressedAndTheOriginalErrorIsKept() {
    enqueueDownload();
    final FaultFs fs = new FaultFs(dir.getFileSystem());
    fs.failDelete = true;
    final Path faulty = fs.wrap(dir.resolve("out.csv"));

    assertThatThrownBy(() -> client.lists().download("l-1", faulty, null))
        .isInstanceOf(UncheckedIOException.class)
        .hasMessageContaining("could not be written")
        .satisfies(
            t ->
                assertThat(t.getSuppressed())
                    .anyMatch(
                        x -> x instanceof IOException && "delete failed".equals(x.getMessage())));
  }

  @Test
  void aResponseCloseFailureAfterACompleteCopyAndMoveKeepsTheCompleteFileAndRaisesConnection(
      ) throws IOException {
    enqueueDownload();
    failResponseClose(() -> new IOException("response close failed"));
    final Path target = dir.resolve("complete.csv");

    assertThatThrownBy(() -> client.lists().download("l-1", target, null))
        .isInstanceOf(ConnectionException.class);

    assertThat(Files.readString(target)).isEqualTo(CSV);
    try (var files = Files.list(dir)) {
      assertThat(files.map(p -> p.getFileName().toString())).containsExactly("complete.csv");
    }
  }

  @Test
  void theDownloadJavadocStatesWhatHappensWhenClosingTheResponseFailsAfterACompleteCopy()
      throws IOException {
    final String source =
        Files.readString(Path.of("src/main/java/com/emailawesome/sdk/Lists.java"));
    final String javadoc = source.substring(0, source.indexOf("public void download(String listId, Path"));
    assertThat(javadoc.substring(javadoc.lastIndexOf("/**")))
        .containsIgnoringCase("closing the response")
        .containsIgnoringCase("complete")
        .contains("ConnectionException");
  }

  // ---- response-close fault injection: swaps the client's private HttpClient ----

  private void failResponseClose(Supplier<Exception> failure) {
    try {
      final java.lang.reflect.Field f = EmailAwesomeClient.class.getDeclaredField("http");
      f.setAccessible(true);
      f.set(client, new CloseFailingHttpClient((HttpClient) f.get(client), failure));
    } catch (ReflectiveOperationException e) {
      throw new AssertionError(e);
    }
  }

  private static final class CloseFailingHttpClient extends HttpClient {
    private final HttpClient d;
    private final Supplier<Exception> failure;

    CloseFailingHttpClient(HttpClient d, Supplier<Exception> failure) {
      this.d = d;
      this.failure = failure;
    }

    @Override
    public <T> HttpResponse<T> send(HttpRequest r, HttpResponse.BodyHandler<T> h)
        throws IOException, InterruptedException {
      final HttpResponse<T> real = d.send(r, h);
      if (!(real.body() instanceof InputStream)) {
        return real;
      }
      final InputStream body = (InputStream) real.body();
      final InputStream failing =
          new java.io.FilterInputStream(body) {
            @Override
            public void close() throws IOException {
              in.close();
              final Exception e = failure.get();
              if (e instanceof IOException) {
                throw (IOException) e;
              }
              throw (RuntimeException) e;
            }
          };
      return new HttpResponse<T>() {
        @Override public int statusCode() { return real.statusCode(); }
        @Override public HttpRequest request() { return real.request(); }
        @Override public Optional<HttpResponse<T>> previousResponse() { return real.previousResponse(); }
        @Override public HttpHeaders headers() { return real.headers(); }
        @SuppressWarnings("unchecked")
        @Override public T body() { return (T) failing; }
        @Override public Optional<SSLSession> sslSession() { return real.sslSession(); }
        @Override public URI uri() { return real.uri(); }
        @Override public Version version() { return real.version(); }
      };
    }

    @Override public Optional<CookieHandler> cookieHandler() { return d.cookieHandler(); }
    @Override public Optional<Duration> connectTimeout() { return d.connectTimeout(); }
    @Override public Redirect followRedirects() { return d.followRedirects(); }
    @Override public Optional<ProxySelector> proxy() { return d.proxy(); }
    @Override public SSLContext sslContext() { return d.sslContext(); }
    @Override public SSLParameters sslParameters() { return d.sslParameters(); }
    @Override public Optional<Authenticator> authenticator() { return d.authenticator(); }
    @Override public Version version() { return d.version(); }
    @Override public Optional<Executor> executor() { return d.executor(); }
    @Override
    public <T> CompletableFuture<HttpResponse<T>> sendAsync(HttpRequest r, HttpResponse.BodyHandler<T> h) {
      return d.sendAsync(r, h);
    }
    @Override
    public <T> CompletableFuture<HttpResponse<T>> sendAsync(
        HttpRequest r, HttpResponse.BodyHandler<T> h, PushPromiseHandler<T> p) {
      return d.sendAsync(r, h, p);
    }
  }

  // ---- test-only file system whose output streams fail on close() ----

  private static final class FaultFs extends FileSystem {
    private final FileSystem base;
    private final FaultProvider provider;
    volatile boolean failDelete;

    FaultFs(FileSystem base) {
      this.base = base;
      this.provider = new FaultProvider(this, base.provider());
    }

    Path wrap(Path p) {
      return new FaultPath(this, p);
    }

    @Override public FileSystemProvider provider() { return provider; }
    @Override public void close() {}
    @Override public boolean isOpen() { return true; }
    @Override public boolean isReadOnly() { return false; }
    @Override public String getSeparator() { return base.getSeparator(); }
    @Override public Iterable<Path> getRootDirectories() { return base.getRootDirectories(); }
    @Override public Iterable<FileStore> getFileStores() { return base.getFileStores(); }
    @Override public Set<String> supportedFileAttributeViews() { return base.supportedFileAttributeViews(); }
    @Override public Path getPath(String first, String... more) { return wrap(base.getPath(first, more)); }
    @Override public PathMatcher getPathMatcher(String s) { return base.getPathMatcher(s); }
    @Override public UserPrincipalLookupService getUserPrincipalLookupService() { return base.getUserPrincipalLookupService(); }
    @Override public WatchService newWatchService() throws IOException { return base.newWatchService(); }
  }

  private static Path unwrap(Path p) {
    return ((FaultPath) p).delegate;
  }

  private static final class FaultProvider extends FileSystemProvider {
    private final FaultFs fs;
    private final FileSystemProvider d;

    FaultProvider(FaultFs fs, FileSystemProvider d) {
      this.fs = fs;
      this.d = d;
    }

    @Override public String getScheme() { return "faultfs"; }
    @Override public FileSystem newFileSystem(URI uri, Map<String, ?> env) { return fs; }
    @Override public FileSystem getFileSystem(URI uri) { return fs; }
    @Override public Path getPath(URI uri) { return fs.wrap(d.getPath(uri)); }

    @Override
    public OutputStream newOutputStream(Path path, OpenOption... options) throws IOException {
      final OutputStream real = d.newOutputStream(unwrap(path), options);
      return new OutputStream() {
        @Override public void write(int b) throws IOException { real.write(b); }
        @Override public void write(byte[] b, int off, int len) throws IOException { real.write(b, off, len); }
        @Override public void flush() throws IOException { real.flush(); }
        @Override
        public void close() throws IOException {
          real.close(); // every byte reaches the file ...
          throw new IOException("deferred write-back failure"); // ... then close reports EIO
        }
      };
    }

    @Override
    public SeekableByteChannel newByteChannel(Path p, Set<? extends OpenOption> o, FileAttribute<?>... a) throws IOException {
      return d.newByteChannel(unwrap(p), o, a);
    }
    @Override
    public DirectoryStream<Path> newDirectoryStream(Path p, DirectoryStream.Filter<? super Path> f) throws IOException {
      return d.newDirectoryStream(unwrap(p), x -> f.accept(fs.wrap(x)));
    }
    @Override public void createDirectory(Path p, FileAttribute<?>... a) throws IOException { d.createDirectory(unwrap(p), a); }
    @Override
    public void delete(Path p) throws IOException {
      if (fs.failDelete) {
        throw new IOException("delete failed");
      }
      d.delete(unwrap(p));
    }
    @Override public void copy(Path s, Path t, CopyOption... o) throws IOException { d.copy(unwrap(s), unwrap(t), o); }
    @Override public void move(Path s, Path t, CopyOption... o) throws IOException { d.move(unwrap(s), unwrap(t), o); }
    @Override public boolean isSameFile(Path a, Path b) throws IOException { return d.isSameFile(unwrap(a), unwrap(b)); }
    @Override public boolean isHidden(Path p) throws IOException { return d.isHidden(unwrap(p)); }
    @Override public FileStore getFileStore(Path p) throws IOException { return d.getFileStore(unwrap(p)); }
    @Override public void checkAccess(Path p, AccessMode... m) throws IOException { d.checkAccess(unwrap(p), m); }
    @Override
    public <V extends FileAttributeView> V getFileAttributeView(Path p, Class<V> t, LinkOption... o) {
      return d.getFileAttributeView(unwrap(p), t, o);
    }
    @Override
    public <A extends BasicFileAttributes> A readAttributes(Path p, Class<A> t, LinkOption... o) throws IOException {
      return d.readAttributes(unwrap(p), t, o);
    }
    @Override
    public Map<String, Object> readAttributes(Path p, String a, LinkOption... o) throws IOException {
      return d.readAttributes(unwrap(p), a, o);
    }
    @Override
    public void setAttribute(Path p, String a, Object v, LinkOption... o) throws IOException {
      d.setAttribute(unwrap(p), a, v, o);
    }
  }

  private static final class FaultPath implements Path {
    private final FaultFs fs;
    final Path delegate;

    FaultPath(FaultFs fs, Path delegate) {
      this.fs = fs;
      this.delegate = delegate;
    }

    @Override public FileSystem getFileSystem() { return fs; }
    @Override public boolean isAbsolute() { return delegate.isAbsolute(); }
    @Override public Path getRoot() { return delegate.getRoot() == null ? null : fs.wrap(delegate.getRoot()); }
    @Override public Path getFileName() { return delegate.getFileName() == null ? null : fs.wrap(delegate.getFileName()); }
    @Override public Path getParent() { return delegate.getParent() == null ? null : fs.wrap(delegate.getParent()); }
    @Override public int getNameCount() { return delegate.getNameCount(); }
    @Override public Path getName(int i) { return fs.wrap(delegate.getName(i)); }
    @Override public Path subpath(int b, int e) { return fs.wrap(delegate.subpath(b, e)); }
    @Override public boolean startsWith(Path o) { return delegate.startsWith(unwrap(o)); }
    @Override public boolean endsWith(Path o) { return delegate.endsWith(unwrap(o)); }
    @Override public Path normalize() { return fs.wrap(delegate.normalize()); }
    @Override public Path resolve(Path o) { return fs.wrap(delegate.resolve(unwrap(o))); }
    @Override public Path relativize(Path o) { return fs.wrap(delegate.relativize(unwrap(o))); }
    @Override public URI toUri() { return delegate.toUri(); }
    @Override public Path toAbsolutePath() { return fs.wrap(delegate.toAbsolutePath()); }
    @Override public Path toRealPath(LinkOption... o) throws IOException { return fs.wrap(delegate.toRealPath(o)); }
    @Override
    public WatchKey register(WatchService w, WatchEvent.Kind<?>[] e, WatchEvent.Modifier... m) throws IOException {
      return delegate.register(w, e, m);
    }
    @Override public int compareTo(Path o) { return delegate.compareTo(unwrap(o)); }
    @Override public boolean equals(Object o) { return o instanceof FaultPath && delegate.equals(((FaultPath) o).delegate); }
    @Override public int hashCode() { return delegate.hashCode(); }
    @Override public String toString() { return delegate.toString(); }
    @Override public Iterator<Path> iterator() {
      final Iterator<Path> it = delegate.iterator();
      return new Iterator<Path>() {
        @Override public boolean hasNext() { return it.hasNext(); }
        @Override public Path next() { return fs.wrap(it.next()); }
      };
    }
  }
}
