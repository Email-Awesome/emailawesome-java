package com.emailawesome.sdk;

import com.emailawesome.sdk.internal.Models;
import com.emailawesome.sdk.errors.ApiException;
import com.emailawesome.sdk.errors.BadRequestException;
import com.emailawesome.sdk.errors.ConnectionException;
import com.emailawesome.sdk.internal.Multipart;
import com.emailawesome.sdk.model.EmailAddressStatus;
import com.emailawesome.sdk.model.ListExport;
import com.emailawesome.sdk.model.UploadListRequest;
import com.emailawesome.sdk.model.ValidationList;
import com.emailawesome.sdk.model.ValidationListDetails;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Collections;
import java.util.Map;
import java.util.Set;

/**
 * Operations on lists of emails: upload a CSV, follow its progress and download the results.
 * Obtain it with {@link EmailAwesomeClient#lists()}.
 *
 * <p>Uploads and downloads are streamed: a file of any size is processed with a small, constant
 * amount of memory.
 */
public final class Lists {
  private static final String LISTS_PATH = "/api/validations/lists";
  private static final String UPLOAD_PATH = "/api/validations/lists_bulk?include_emails=false";
  private static final int BUFFER_SIZE = 64 * 1024;

  private final EmailAwesomeClient client;

  Lists(EmailAwesomeClient client) {
    this.client = client;
  }

  /**
   * Uploads a CSV file to be validated. The file is streamed, never held in memory. Never retried:
   * on a timeout, network failure or 5xx the exception has {@code outcomeUnknown()} set to true.
   * Uploading the same file twice is rejected with a {@link
   * com.emailawesome.sdk.errors.DuplicateListUploadException}.
   *
   * <p>A stream given to the request is read but not closed: closing it stays with the caller. A
   * stream-backed request can be uploaded only once; a second upload, even after a failure, is
   * rejected locally with a {@link BadRequestException} before any request is sent.
   *
   * <p>The client timeout is not a whole-call limit here: it covers the wait for the response
   * after the last byte is sent and, while the file is being sent, it is an idle timeout reset
   * every time a chunk is read from the source and handed to the connection. A slow upload that
   * keeps progressing completes; one that makes no progress for a full timeout is aborted (the
   * connection is closed) with a {@link com.emailawesome.sdk.errors.TimeoutException} whose
   * {@code outcomeUnknown()} is true. On JDK 16+ the connection is closed at that point. On JDK
   * 11-15 the same holds while the file is being sent; if the server stops responding after the
   * whole file was sent, the caller still gets the {@code TimeoutException} at the idle timeout,
   * but the connection is only released by a one hour last-resort cap.
   *
   * @param request the file and optional contact list id
   * @return the created list
   */
  public ValidationList upload(UploadListRequest request) {
    if (request == null) {
      throw invalid("Request is required");
    }
    final String filename = request.getFilename();
    if (filename == null || filename.isEmpty()) {
      throw invalid("A file and a file name are required");
    }
    final String listId = request.getContactListId();
    if (listId != null && (listId.indexOf('\r') >= 0 || listId.indexOf('\n') >= 0)) {
      throw invalid("Contact list id must not contain line breaks");
    }
    final InputStream content;
    try {
      content = request.openContent();
    } catch (Multipart.ReusedException e) {
      throw invalid("The request was already used and cannot be uploaded again");
    } catch (IllegalStateException e) {
      throw invalid("A file and a file name are required");
    } catch (IOException | RuntimeException e) {
      throw invalid("File could not be read");
    }
    try {
      final Multipart multipart = new Multipart();
      if (request.getContactListId() != null) {
        multipart.field("contact_list_id", request.getContactListId());
      }
      multipart.file("file", filename, "text/csv", content);
      final EmailAwesomeClient.RawResponse response =
          client.sendStreaming(UPLOAD_PATH, multipart::publisher, multipart.contentType());
      final Map<String, Object> wire = parseObject(response);
      try {
        return Models.validationList(wire);
      } catch (RuntimeException e) {
        throw ErrorMapper.malformed(response.status());
      }
    } finally {
      try {
        content.close();
      } catch (IOException ignored) {
        // already closed
      }
    }
  }

  /**
   * Fetches a list with its progress and metrics. Retried as a safe operation.
   *
   * @param listId the list id (not empty, not {@code .} or {@code ..})
   * @return the list details
   */
  public ValidationListDetails get(String listId) {
    final String id = encodeId(listId);
    final EmailAwesomeClient.RawResponse response =
        client.send("GET", LISTS_PATH + "/" + id, null, true);
    final Map<String, Object> wire = parseObject(response);
    try {
      return Models.listDetails(wire);
    } catch (RuntimeException e) {
      throw ErrorMapper.malformed(response.status());
    }
  }

  /**
   * Creates a link to download the results of a list as CSV. Retried as a safe operation. Does not
   * wait for the list to finish: an unfinished list exports what is available.
   *
   * @param listId the list id
   * @param statuses only include these statuses; null or empty includes all
   * @return the export, with a short-lived signed link
   */
  public ListExport exportLink(String listId, Set<EmailAddressStatus> statuses) {
    return Models.listExport(parseObject(exportResponse(exportPath(listId, statuses))));
  }

  private String exportPath(String listId, Set<EmailAddressStatus> statuses) {
    final String id = encodeId(listId);
    final StringBuilder path =
        new StringBuilder(LISTS_PATH).append('/').append(id).append("/export");
    char sep = '?';
    if (statuses != null) {
      for (final EmailAddressStatus status : statuses) {
        path.append(sep)
            .append("status=")
            .append(URLEncoder.encode(status.raw(), StandardCharsets.UTF_8));
        sep = '&';
      }
    }
    return path.toString();
  }

  private EmailAwesomeClient.RawResponse exportResponse(String path) {
    return client.send("POST", path, null, true);
  }

  /**
   * Downloads the results of a list to a file, streaming them. First creates the export link (see
   * {@link #exportLink(String, Set)}), then fetches the link without the API key and without
   * following redirects. Both steps are retried as safe operations; the download only until its
   * first byte arrives.
   *
   * <p>The body is written to a temporary file in the destination directory and moved over the
   * destination only once complete; on any failure the temporary file is removed and an existing
   * destination is left unchanged. The result takes the permissions of the file it replaces, or
   * the default for a new file. A symlink at the destination is replaced by the new file, not
   * followed.
   *
   * <p>The download link must use https; plain http is accepted only for the host {@code
   * localhost}, {@code 127.0.0.1} or {@code [::1]} (exact, case-insensitive match). Any other link
   * is rejected before a request is sent. The client timeout covers the wait for the response
   * headers and the first body byte; after that it is an idle timeout between chunks.
   *
   * <p>If closing the response fails after a complete copy, the file is complete and a {@link
   * ConnectionException} is raised.
   *
   * @param listId the list id
   * @param destination the file to write
   * @param statuses only include these statuses; null or empty includes all
   * @throws ApiException when the API or the link host answers with a non-2xx status, or the link
   *     is not acceptable (the exception carries the status of the export response)
   * @throws com.emailawesome.sdk.errors.TimeoutException when the body stalls for a full timeout
   * @throws ConnectionException when the connection fails
   * @throws UncheckedIOException when the destination cannot be written
   */
  public void download(String listId, Path destination, Set<EmailAddressStatus> statuses) {
    if (destination == null) {
      throw invalid("Destination is required");
    }
    final EmailAwesomeClient.RawResponse exportResponse =
        exportResponse(exportPath(listId, statuses));
    final ListExport export = Models.listExport(parseObject(exportResponse));
    final int exportStatus = exportResponse.status();
    try (InputStream in = client.openDownload(requireLink(export, exportStatus), exportStatus)) {
      final Path parent = parentOf(destination);
      final Path temp;
      try {
        temp = createTemp(parent);
      } catch (IOException e) {
        throw new UncheckedIOException("Destination could not be opened", e);
      }
      try {
        try (OutputStream out = Files.newOutputStream(temp, StandardOpenOption.WRITE)) {
          copy(in, out);
        } catch (IOException e) {
          throw new UncheckedIOException("Destination could not be written", e);
        }
        applyFinalPermissions(temp, destination, parent);
        moveInto(temp, destination);
      } catch (Throwable t) {
        try {
          Files.deleteIfExists(temp);
        } catch (IOException deleteFailure) {
          t.addSuppressed(deleteFailure);
        }
        throw t;
      }
    } catch (IOException e) {
      throw new ConnectionException(
          "Connection failed (" + e.getClass().getSimpleName() + ")", false);
    }
  }

  private static Path parentOf(Path destination) {
    final Path parent = destination.toAbsolutePath().getParent();
    return parent == null ? destination.toAbsolutePath() : parent;
  }

  private static Path createTemp(Path parent) throws IOException {
    if (parent.getFileSystem().supportedFileAttributeViews().contains("posix")) {
      return Files.createTempFile(
          parent,
          ".ea-",
          ".tmp",
          PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
    }
    return Files.createTempFile(parent, ".ea-", ".tmp");
  }

  /**
   * Sets the permissions the file will have once moved: those of the file it replaces, or the
   * default for a new file (the umask applies) when the destination does not exist or is a symlink.
   */
  private static void applyFinalPermissions(Path temp, Path destination, Path parent) {
    if (!temp.getFileSystem().supportedFileAttributeViews().contains("posix")) {
      return;
    }
    try {
      final Set<PosixFilePermission> permissions;
      if (Files.exists(destination, LinkOption.NOFOLLOW_LINKS)
          && !Files.isSymbolicLink(destination)) {
        permissions = Files.getPosixFilePermissions(destination, LinkOption.NOFOLLOW_LINKS);
      } else {
        final Path probe = Files.createTempFile(parent, ".ea-", ".perm", new FileAttribute<?>[0]);
        try {
          Files.delete(probe);
          Files.createFile(probe);
          permissions = Files.getPosixFilePermissions(probe, LinkOption.NOFOLLOW_LINKS);
        } finally {
          Files.deleteIfExists(probe);
        }
      }
      Files.setPosixFilePermissions(temp, permissions);
    } catch (IOException e) {
      throw new UncheckedIOException("Destination could not be written", e);
    }
  }

  private static void moveInto(Path temp, Path destination) {
    try {
      try {
        Files.move(temp, destination, StandardCopyOption.ATOMIC_MOVE);
      } catch (AtomicMoveNotSupportedException e) {
        Files.move(temp, destination, StandardCopyOption.REPLACE_EXISTING);
      }
    } catch (IOException e) {
      throw new UncheckedIOException("Destination could not be written", e);
    }
  }

  /**
   * Downloads the results of a list to a stream, as {@link #download(String, Path, Set)}. The
   * stream is flushed, never closed. After a mid-stream failure it holds the bytes written so far.
   *
   * @param listId the list id
   * @param destination the stream to write
   * @param statuses only include these statuses; null or empty includes all
   * @throws ApiException when the API or the link host answers with a non-2xx status, or the link
   *     is not https (or http on a loopback host)
   * @throws com.emailawesome.sdk.errors.TimeoutException when the body stalls for a full timeout
   * @throws ConnectionException when the connection fails
   * @throws UncheckedIOException when the destination cannot be written
   */
  public void download(String listId, OutputStream destination, Set<EmailAddressStatus> statuses) {
    if (destination == null) {
      throw invalid("Destination is required");
    }
    final EmailAwesomeClient.RawResponse exportResponse =
        exportResponse(exportPath(listId, statuses));
    final ListExport export = Models.listExport(parseObject(exportResponse));
    final int exportStatus = exportResponse.status();
    try (InputStream in = client.openDownload(requireLink(export, exportStatus), exportStatus)) {
      copy(in, destination);
    } catch (IOException e) {
      throw new ConnectionException(
          "Connection failed (" + e.getClass().getSimpleName() + ")", false);
    }
  }

  /** Copies and flushes; read failures become connection errors, write failures stay local. */
  private static void copy(InputStream in, OutputStream out) throws IOException {
    final byte[] buffer = new byte[BUFFER_SIZE];
    while (true) {
      final int n;
      try {
        n = in.read(buffer);
      } catch (IOException e) {
        throw new ConnectionException(
            "Download interrupted (" + e.getClass().getSimpleName() + ")", false);
      }
      if (n < 0) {
        break;
      }
      try {
        out.write(buffer, 0, n);
      } catch (IOException e) {
        throw new UncheckedIOException("Destination could not be written", e);
      }
    }
    try {
      out.flush();
    } catch (IOException e) {
      throw new UncheckedIOException("Destination could not be written", e);
    }
  }

  private static String requireLink(ListExport export, int status) {
    final String link = export.getDownloadLink();
    if (link == null || link.isEmpty()) {
      throw new ApiException(
          "Unexpected response body", status, Collections.<String>emptyList(),
          Collections.<String>emptyList(), null, "");
    }
    return link;
  }

  private static String encodeId(String id) {
    if (id == null || id.isEmpty() || ".".equals(id) || "..".equals(id)) {
      throw invalid("List id is invalid");
    }
    return URLEncoder.encode(id, StandardCharsets.UTF_8).replace("+", "%20");
  }

  private static Map<String, Object> parseObject(EmailAwesomeClient.RawResponse response) {
    return ErrorMapper.readObject(response);
  }

  private static BadRequestException invalid(String message) {
    return new BadRequestException(
        message, 400, Collections.<String>emptyList(), Collections.<String>emptyList(), null, "");
  }
}
