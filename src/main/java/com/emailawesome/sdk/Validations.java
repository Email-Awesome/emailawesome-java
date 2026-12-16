package com.emailawesome.sdk;

import com.emailawesome.sdk.internal.Models;
import com.emailawesome.sdk.errors.ApiException;
import com.emailawesome.sdk.errors.BadRequestException;
import com.emailawesome.sdk.errors.CallbackParseException;
import com.emailawesome.sdk.model.BulkValidationResult;
import com.emailawesome.sdk.model.Callback;
import com.emailawesome.sdk.model.CreateBulkValidationRequest;
import com.emailawesome.sdk.model.CreateValidationRequest;
import com.emailawesome.sdk.model.Validation;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Operations on validations: create, createBulk (up to 200 emails in one request) and get. Obtain
 * it with {@link EmailAwesomeClient#validations()}.
 */
public final class Validations {
  private static final String PATH = "/api/validations/email_validation";

  private static final String BULK_PATH = "/api/validations/email_validation_bulk";
  private static final int MAX_BULK_EMAILS = 200;

  private final EmailAwesomeClient client;

  Validations(EmailAwesomeClient client) {
    this.client = client;
  }

  /**
   * Recommended. Most accurate result.
   *
   * <p>Creates an asynchronous validation. The result is delivered to the request's callback (see
   * {@link Callbacks#parse(String)}) or can be fetched with {@link #get(String)}. Never retried: on
   * a timeout, network failure or 5xx the exception has {@code outcomeUnknown()} set to true.
   *
   * @param request the request
   * @return the validation as created, usually still pending
   * @throws ApiException when the request fails, or the 2xx body is not a valid validation
   *     (malformed response)
   */
  public Validation create(CreateValidationRequest request) {
    if (request == null) {
      throw invalid("Request is required");
    }
    final ObjectNode body = ErrorMapper.MAPPER.createObjectNode();
    body.put("email", request.getEmail());
    final Collection<String> secrets = putCallback(body, request.getCallback());
    body.put("force_cache_refresh", request.isForceCacheRefresh());
    final String json;
    try {
      json = ErrorMapper.MAPPER.writeValueAsString(body);
    } catch (JsonProcessingException e) {
      throw invalid("Request could not be serialised");
    }
    return toValidation(client.send("POST", PATH, json, false, secrets));
  }

  /**
   * Recommended. Most accurate result.
   *
   * <p>Creates asynchronous validations for 1 to 200 emails in a single request (more is rejected
   * locally with a {@link BadRequestException}, no request sent). Each result is delivered to the
   * request's callback or can be fetched with {@link #get(String)}. Never retried: on a timeout,
   * network failure or 5xx the exception has {@code outcomeUnknown()} set to true.
   *
   * @param request the request
   * @return the accepted validations and the rejected entries
   * @throws ApiException when the request fails, or the 2xx body is not a valid bulk result
   *     (malformed response)
   */
  public BulkValidationResult createBulk(CreateBulkValidationRequest request) {
    if (request == null) {
      throw invalid("Request is required");
    }
    final List<String> emails = request.getEmails();
    if (emails == null || emails.isEmpty() || emails.size() > MAX_BULK_EMAILS) {
      throw invalid("Emails must contain between 1 and " + MAX_BULK_EMAILS + " addresses");
    }
    if (request.getContactListId() != null && hasLineBreak(request.getContactListId())) {
      throw invalid("Contact list id must not contain line breaks");
    }
    final ObjectNode body = ErrorMapper.MAPPER.createObjectNode();
    final ArrayNode list = body.putArray("emails");
    for (final String email : emails) {
      list.add(email);
    }
    final Collection<String> secrets = putCallback(body, request.getCallback());
    if (request.getContactListId() != null) {
      body.put("contact_list_id", request.getContactListId());
    }
    final String json;
    try {
      json = ErrorMapper.MAPPER.writeValueAsString(body);
    } catch (JsonProcessingException e) {
      throw invalid("Request could not be serialised");
    }
    final EmailAwesomeClient.RawResponse response =
        client.send("POST", BULK_PATH, json, false, secrets);
    final Map<String, Object> wire = ErrorMapper.readObject(response);
    try {
      return Models.bulk(wire);
    } catch (RuntimeException e) {
      throw ErrorMapper.malformed(response.status());
    }
  }

  private static boolean hasLineBreak(String value) {
    return value.indexOf('\r') >= 0 || value.indexOf('\n') >= 0;
  }

  private static Collection<String> putCallback(ObjectNode body, Callback callback) {
    Collection<String> secrets = Collections.emptyList();
    if (callback != null) {
      final ObjectNode rc = body.putObject("results_callback");
      rc.put("url", callback.getUrl());
      rc.put("method", callback.getMethod());
      final Map<String, String> headers = callback.getHeaders();
      if (headers != null) {
        final ObjectNode h = rc.putObject("headers");
        for (final Map.Entry<String, String> e : headers.entrySet()) {
          h.put(e.getKey(), e.getValue());
        }
        secrets = headers.values();
      }
    }
    return secrets;
  }

  /**
   * Fetches a validation by id. Retried as a safe operation.
   *
   * @param id the validation id (not empty, not {@code .} or {@code ..})
   * @return the validation
   * @throws ApiException when the request fails, or the 2xx body is not a valid validation
   *     (malformed response)
   */
  public Validation get(String id) {
    if (id == null || id.isEmpty() || ".".equals(id) || "..".equals(id)) {
      throw invalid("Validation id is invalid");
    }
    final String encoded = URLEncoder.encode(id, StandardCharsets.UTF_8).replace("+", "%20");
    return toValidation(client.send("GET", PATH + "/" + encoded, null, true));
  }

  private static Validation toValidation(EmailAwesomeClient.RawResponse response) {
    try {
      return Callbacks.parse(response.body());
    } catch (CallbackParseException e) {
      throw ErrorMapper.malformed(response.status());
    }
  }

  private static BadRequestException invalid(String message) {
    return new BadRequestException(
        message, 400, Collections.<String>emptyList(), Collections.<String>emptyList(), null, "");
  }
}
