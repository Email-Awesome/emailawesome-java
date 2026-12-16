package com.emailawesome.sdk;

import static org.assertj.core.api.Assertions.assertThat;

import com.emailawesome.sdk.contract.PrismHarness;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

/**
 * Contract smoke test: the core transport talks to a Prism mock of openapi/public-sdk-v1.yaml.
 * Skipped unless PRISM=1. Lives in this package to reach the package-private {@code send}.
 */
@ExtendWith(PrismHarness.class)
class CoreContractSmokeTest {

  @Test
  void getMyWalletAgainstPrismReturnsAJsonObject() {
    try (EmailAwesomeClient client =
        EmailAwesomeClient.builder()
            .apiKey("prism-test-key")
            .baseUrl(PrismHarness.baseUrl())
            .build()) {
      final EmailAwesomeClient.RawResponse res = client.send("GET", "/api/billing/me", null, true);
      assertThat(res.status()).isEqualTo(200);
      assertThat(res.body().trim()).startsWith("{");
      assertThat(res.header("content-type")).contains("application/json");
    }
  }
}
