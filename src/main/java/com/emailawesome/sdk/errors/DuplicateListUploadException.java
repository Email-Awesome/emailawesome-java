package com.emailawesome.sdk.errors;

import java.util.List;

/** HTTP 409: the list was uploaded before. Mapped by status alone. */
public class DuplicateListUploadException extends ApiException {
  private static final long serialVersionUID = 1L;

  private final String earlierListId;
  private final String earlierListName;
  private final String earlierListCreationDate;

  /**
   * Creates the exception from already redacted values.
   *
   * @param message the exception message
   * @param codes error codes
   * @param messages error messages
   * @param requestId the request id, or null
   * @param rawBody the redacted raw body
   * @param earlierListId id of the earlier list, or null
   * @param earlierListName name of the earlier list, or null
   * @param earlierListCreationDate creation date of the earlier list, or null
   */
  public DuplicateListUploadException(
      String message,
      List<String> codes,
      List<String> messages,
      String requestId,
      String rawBody,
      String earlierListId,
      String earlierListName,
      String earlierListCreationDate) {
    super(message, 409, codes, messages, requestId, rawBody);
    this.earlierListId = earlierListId;
    this.earlierListName = earlierListName;
    this.earlierListCreationDate = earlierListCreationDate;
  }

  /**
   * Earlier list id.
   *
   * @return the id, or null unless the first error carried id, name and creation date
   */
  public String earlierListId() {
    return earlierListId;
  }

  /**
   * Earlier list name.
   *
   * @return the name, or null
   */
  public String earlierListName() {
    return earlierListName;
  }

  /**
   * Earlier list creation date.
   *
   * @return the date as sent by the API, or null
   */
  public String earlierListCreationDate() {
    return earlierListCreationDate;
  }
}
