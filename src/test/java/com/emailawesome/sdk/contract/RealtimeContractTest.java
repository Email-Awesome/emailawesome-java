package com.emailawesome.sdk.contract;

import static org.assertj.core.api.Assertions.assertThat;

import com.emailawesome.sdk.EmailAwesomeClient;
import com.emailawesome.sdk.model.RealtimeMode;
import com.emailawesome.sdk.model.RealtimeResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

/** The validateRealtimeDirect and validateRealtimeDirectExtended against the Prism mock; skipped unless PRISM=1. */
@ExtendWith(PrismHarness.class)
class RealtimeContractTest {

  private static EmailAwesomeClient client() {
    return EmailAwesomeClient.builder()
        .apiKey("ea_contract_test")
        .baseUrl(PrismHarness.baseUrl())
        .build();
  }

  @Test
  void standardModeSucceedsAndParsesIntoARealtimeResult() {
    try (EmailAwesomeClient c = client()) {
      final RealtimeResult out = c.realtime().validate("jane@example.com", RealtimeMode.STANDARD);
      assertThat(out).isNotNull();
      assertThat(out.getMxRecords()).isNotNull();
      assertThat(out.getIps()).isNotNull();
      assertThat(out.raw()).isNotNull();
      assertDocumentedFields(out);
    }
  }

  @Test
  void extendedModeSucceedsAndParsesIntoARealtimeResult() {
    try (EmailAwesomeClient c = client()) {
      final RealtimeResult out = c.realtime().validate("jane@example.com", RealtimeMode.EXTENDED);
      assertThat(out).isNotNull();
      assertThat(out.raw()).isNotNull();
      assertDocumentedFields(out);
    }
  }

  /** The bundle documents deliverable, risk_level and mx priority/exchange; all are read from the wire. */
  private static void assertDocumentedFields(RealtimeResult out) {
    assertThat(out.raw()).containsKeys("deliverable", "risk_level");
    assertThat(read(out, "getDeliverable")).isEqualTo(out.raw().get("deliverable"));
    final Object risk = read(out, "getRiskLevel");
    assertThat(risk).isNotNull();
    assertThat(read(risk, "raw")).isEqualTo(out.raw().get("risk_level"));
    assertThat(out.getMxRecords()).isNotEmpty();
    final Object mx = out.getMxRecords().get(0);
    assertThat(read(mx, "getPriority")).isNotNull();
    assertThat(read(mx, "getExchange")).isNotNull();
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
