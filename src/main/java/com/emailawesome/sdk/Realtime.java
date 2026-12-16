package com.emailawesome.sdk;

import com.emailawesome.sdk.internal.Models;
import com.emailawesome.sdk.errors.ApiException;
import com.emailawesome.sdk.errors.BadRequestException;
import com.emailawesome.sdk.internal.Text;
import com.emailawesome.sdk.model.RealtimeMode;
import com.emailawesome.sdk.model.RealtimeResult;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Duration;
import java.util.Collections;
import java.util.Map;

/**
 * Realtime validation. Obtain it with {@link EmailAwesomeClient#realtime()}. Faster, but may be
 * less conclusive than async validation. Use async validation when accuracy matters.
 */
public final class Realtime {
  static final Duration STANDARD_TIMEOUT = Duration.ofSeconds(15);
  static final Duration EXTENDED_TIMEOUT = Duration.ofSeconds(40);

  private static final String DIRECT_PATH = "/api/validations/email_validation/realtime/direct";
  private static final String EXTENDED_PATH = DIRECT_PATH + "/extended";

  private final EmailAwesomeClient client;

  Realtime(EmailAwesomeClient client) {
    this.client = client;
  }

  /**
   * Faster, but may be less conclusive than async validation. Use async validation when accuracy
   * matters.
   *
   * <p>Validates one address in a single call. Never retried (each call may be billed). A blank
   * (Unicode White_Space only) or null email, or a null mode, is rejected locally with a {@link
   * BadRequestException} and no request is sent. The client timeout is 15 s for standard mode and
   * 40 s for extended mode.
   *
   * @param email the address to validate
   * @param mode standard or extended
   * @return the result
   * @throws ApiException when the request fails, or the 2xx body is not a valid result (malformed
   *     response)
   */
  public RealtimeResult validate(String email, RealtimeMode mode) {
    if (Text.isBlank(email)) {
      throw invalid("Email is required");
    }
    if (mode == null) {
      throw invalid("Mode is required");
    }
    final boolean extended = mode == RealtimeMode.EXTENDED;
    final ObjectNode body = ErrorMapper.MAPPER.createObjectNode();
    body.put("email_address", email);
    final String json;
    try {
      json = ErrorMapper.MAPPER.writeValueAsString(body);
    } catch (JsonProcessingException e) {
      throw invalid("Request could not be serialised");
    }
    final EmailAwesomeClient.RawResponse response =
        client.sendWithTimeout(
            extended ? EXTENDED_PATH : DIRECT_PATH,
            json,
            extended ? client.realtimeExtendedTimeout() : client.realtimeStandardTimeout(),
            Collections.singletonList(email));
    final Map<String, Object> wire = ErrorMapper.readObject(response);
    try {
      return Models.realtime(wire);
    } catch (RuntimeException e) {
      throw ErrorMapper.malformed(response.status());
    }
  }

  private static BadRequestException invalid(String message) {
    return new BadRequestException(
        message, 400, Collections.<String>emptyList(), Collections.<String>emptyList(), null, "");
  }
}
