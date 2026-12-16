package com.emailawesome.sdk.model;

import com.emailawesome.sdk.internal.Multipart;
import java.io.ByteArrayInputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Input of {@code client.lists().upload(...)}: a CSV file, from a path, a stream or bytes, and an
 * optional contact list id. Immutable, except that a stream source is consumed by the upload.
 *
 * <p>A request backed by a stream is single-use: the stream can be opened once, so a second upload
 * of the same request is rejected locally with a BadRequestException and nothing is sent. Path and
 * byte sources can be uploaded any number of times.
 */
public final class UploadListRequest {
  private final Path path;
  private final InputStream stream;
  private final byte[] bytes;
  private final String filename;
  private final String contactListId;
  private final AtomicBoolean streamConsumed = new AtomicBoolean();

  private UploadListRequest(Builder b) {
    this.path = b.path;
    this.stream = b.stream;
    this.bytes = b.bytes == null ? null : b.bytes.clone();
    this.filename = b.filename;
    this.contactListId = b.contactListId;
  }

  /**
   * Starts a builder.
   *
   * @return a new builder
   */
  public static Builder builder() {
    return new Builder();
  }

  /**
   * The file name sent with the upload.
   *
   * @return the name, or null when no file was set
   */
  public String getFilename() {
    return filename;
  }

  /**
   * The contact list to attach the list to.
   *
   * @return the contact list id, or null when none was set
   */
  public String getContactListId() {
    return contactListId;
  }

  /**
   * Opens the file content. The upload reads it as a stream, so large files are never held in
   * memory. The caller of this method must close the returned stream; for a caller-provided stream
   * the close is a no-op and never reaches the caller's stream. A stream source
   * can be opened only once.
   *
   * @return the content stream
   * @throws IOException when a path source cannot be opened
   * @throws IllegalStateException when no file was set, or a stream source was already opened
   */
  public InputStream openContent() throws IOException {
    if (path != null) {
      return Files.newInputStream(path);
    }
    if (stream != null) {
      if (!streamConsumed.compareAndSet(false, true)) {
        throw new Multipart.ReusedException();
      }
      return new NonClosingInputStream(stream);
    }
    if (bytes != null) {
      return new ByteArrayInputStream(bytes);
    }
    throw new IllegalStateException("No file was set");
  }

  @Override
  public String toString() {
    return "UploadListRequest{filename=" + filename + ", contactListId=" + contactListId + "}";
  }

  /** Passes reads through and ignores close: the caller owns the stream. */
  private static final class NonClosingInputStream extends FilterInputStream {
    NonClosingInputStream(InputStream in) {
      super(in);
    }

    @Override
    public void close() {
      // the caller owns the stream
    }
  }

  /** Builder for {@link UploadListRequest}. Setting a file source replaces any earlier one. */
  public static final class Builder {
    private Path path;
    private InputStream stream;
    private byte[] bytes;
    private String filename;
    private String contactListId;

    private Builder() {}

    /**
     * Uploads a file from disk, named after the file.
     *
     * @param file the file
     * @return this builder
     */
    public Builder file(Path file) {
      this.path = file;
      this.stream = null;
      this.bytes = null;
      this.filename =
          file == null || file.getFileName() == null ? null : file.getFileName().toString();
      return this;
    }

    /**
     * Uploads from a stream. The stream is read once and never closed by the SDK; the request
     * cannot be reused.
     *
     * @param content the content
     * @param filename the file name to send
     * @return this builder
     */
    public Builder file(InputStream content, String filename) {
      this.path = null;
      this.stream = content;
      this.bytes = null;
      this.filename = filename;
      return this;
    }

    /**
     * Uploads in-memory bytes.
     *
     * @param content the content
     * @param filename the file name to send
     * @return this builder
     */
    public Builder file(byte[] content, String filename) {
      this.path = null;
      this.stream = null;
      this.bytes = content;
      this.filename = filename;
      return this;
    }

    /**
     * Attaches the list to a contact list.
     *
     * @param contactListId the contact list id
     * @return this builder
     */
    public Builder contactListId(String contactListId) {
      this.contactListId = contactListId;
      return this;
    }

    /**
     * Builds the request. A missing file or file name is reported when the request is sent.
     *
     * @return the request
     */
    public UploadListRequest build() {
      if (path == null && stream == null && bytes == null) {
        this.filename = null;
      }
      return new UploadListRequest(this);
    }
  }
}
