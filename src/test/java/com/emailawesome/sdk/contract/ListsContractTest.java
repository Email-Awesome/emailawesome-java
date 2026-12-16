package com.emailawesome.sdk.contract;

import static org.assertj.core.api.Assertions.assertThat;

import com.emailawesome.sdk.EmailAwesomeClient;
import com.emailawesome.sdk.model.EmailAddressStatus;
import com.emailawesome.sdk.model.ListExport;
import com.emailawesome.sdk.model.UploadListRequest;
import com.emailawesome.sdk.model.ValidationList;
import com.emailawesome.sdk.model.ValidationListDetails;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

/** The createCsvList, getValidationList, createValidationListExport against the Prism mock. */
@ExtendWith(PrismHarness.class)
class ListsContractTest {

  private static EmailAwesomeClient client() {
    return EmailAwesomeClient.builder()
        .apiKey("ea_contract_test")
        .baseUrl(PrismHarness.baseUrl())
        .build();
  }

  @Test
  void uploadSucceedsAndParsesIntoAValidationList() {
    try (EmailAwesomeClient c = client()) {
      final ValidationList out =
          c.lists()
              .upload(
                  UploadListRequest.builder()
                      .file("email\na@example.com\n".getBytes(StandardCharsets.UTF_8), "a.csv")
                      .contactListId("c-1")
                      .build());
      assertThat(out.raw()).isNotNull();
    }
  }

  @Test
  void getSucceedsAndParsesIntoValidationListDetails() {
    try (EmailAwesomeClient c = client()) {
      final ValidationListDetails out = c.lists().get("some-id");
      assertThat(out.getId()).isNotNull();
      assertThat(out.raw()).isNotNull();
      // the status is the open ValidationStatus; details carry the wire total.
      assertThat(out.getStatus()).isInstanceOf(com.emailawesome.sdk.model.ValidationStatus.class);
      assertThat(out.getStatus().raw()).isEqualTo(out.raw().get("status"));
      assertThat(out.getValidationEmailMetrics()).isNotNull();
      assertThat(read(out.getValidationEmailMetrics(), "getTotal")).isNotNull();
    }
  }

  @Test
  void exportLinkSucceedsAndParsesIntoAListExport() {
    try (EmailAwesomeClient c = client()) {
      final ListExport out =
          c.lists().exportLink("some-id", Collections.singleton(EmailAddressStatus.VALID));
      assertThat(out.getId()).isNotNull();
      assertThat(out.getDownloadLink()).isNotNull();
    }
  }

  /** The result accessors are read by reflection so a missing one fails this case, not compilation. */
  private static Object read(Object target, String method) {
    try {
      return target.getClass().getMethod(method).invoke(target);
    } catch (ReflectiveOperationException e) {
      throw new AssertionError(target.getClass().getSimpleName() + "." + method + "() is missing", e);
    }
  }
}
