package com.emailawesome.sdk.contract;

import static org.assertj.core.api.Assertions.assertThat;

import com.emailawesome.sdk.Callbacks;
import com.emailawesome.sdk.EmailAwesomeClient;
import com.emailawesome.sdk.model.BulkValidationResult;
import com.emailawesome.sdk.model.Callback;
import com.emailawesome.sdk.model.CreateBulkValidationRequest;
import com.emailawesome.sdk.model.CreateValidationRequest;
import com.emailawesome.sdk.model.Validation;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

/** The createValidation/getValidation against the Prism mock; skipped unless PRISM=1. */
@ExtendWith(PrismHarness.class)
class ValidationsContractTest {

  private static EmailAwesomeClient client() {
    return EmailAwesomeClient.builder()
        .apiKey("ea_contract_test")
        .baseUrl(PrismHarness.baseUrl())
        .build();
  }

  @Test
  void createSucceedsAndParsesIntoAValidation() {
    try (EmailAwesomeClient c = client()) {
      final Validation out =
          c.validations()
              .create(
                  CreateValidationRequest.builder()
                      .email("jane@example.com")
                      .callback(
                          Callback.builder()
                              .url("https://hooks.example.com/cb")
                              .method("POST")
                              .headers(Collections.singletonMap("X-A", "b"))
                              .build())
                      .build());
      assertThat(out).isNotNull();
      assertThat(out.getStatus()).isNotNull();
    }
  }

  @Test
  void getSucceedsAndParsesIntoAValidation() {
    try (EmailAwesomeClient c = client()) {
      final Validation out = c.validations().get("some-id");
      assertThat(out.getId()).isNotNull();
    }
  }

  @Test
  void aPrismValidationBodyRoundTripsThroughCallbacksParse() throws Exception {
    try (EmailAwesomeClient c = client()) {
      final Validation out = c.validations().get("some-id");
      final String json = new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(out.raw());
      assertThat(Callbacks.parse(json.getBytes(StandardCharsets.UTF_8)).getId())
          .isEqualTo(out.getId());
    }
  }

  /** CreateBulkValidation against the Prism mock. */
  @Test
  void createBulkSucceedsAndParsesIntoABulkValidationResult() {
    try (EmailAwesomeClient c = client()) {
      final BulkValidationResult out =
          c.validations()
              .createBulk(
                  CreateBulkValidationRequest.builder()
                      .emails(Arrays.asList("a@example.com", "b@example.com"))
                      .callback(
                          Callback.builder()
                              .url("https://hooks.example.com/cb")
                              .method("PUT")
                              .headers(Collections.singletonMap("X-A", "b"))
                              .build())
                      .build());
      assertThat(out.getAcceptedValidations()).isNotNull();
      assertThat(out.getRejectedValidations()).isNotNull();
      assertThat(out.raw()).isNotNull();
    }
  }
}
