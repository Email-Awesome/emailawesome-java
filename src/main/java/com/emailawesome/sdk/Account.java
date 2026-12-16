package com.emailawesome.sdk;

import com.emailawesome.sdk.internal.Models;
import com.emailawesome.sdk.errors.ApiException;
import com.emailawesome.sdk.errors.EmailAwesomeException;
import com.emailawesome.sdk.model.AccountStatus;
import java.util.Map;

/** Account information. Obtain it with {@link EmailAwesomeClient#account()}. */
public final class Account {
  private static final String PATH = "/api/billing/me";

  private final EmailAwesomeClient client;

  Account(EmailAwesomeClient client) {
    this.client = client;
  }

  /**
   * Fetches the account status: credit balance, subscription and top-up settings. Retried as a
   * safe (read-only) request.
   *
   * @return the account status
   * @throws EmailAwesomeException when the request fails
   * @throws ApiException when the 2xx body is not a valid account status (malformed response)
   */
  public AccountStatus status() {
    final EmailAwesomeClient.RawResponse response = client.send("GET", PATH, null, true);
    final Map<String, Object> wire = ErrorMapper.readObject(response);
    try {
      return Models.accountStatus(wire);
    } catch (RuntimeException e) {
      throw ErrorMapper.malformed(response.status());
    }
  }
}
