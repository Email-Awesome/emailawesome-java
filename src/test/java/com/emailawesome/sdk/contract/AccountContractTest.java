package com.emailawesome.sdk.contract;

import static org.assertj.core.api.Assertions.assertThat;

import com.emailawesome.sdk.EmailAwesomeClient;
import com.emailawesome.sdk.model.AccountStatus;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

/** The getMyWallet against the Prism mock; skipped unless PRISM=1. */
@ExtendWith(PrismHarness.class)
class AccountContractTest {

  @Test
  void statusSucceedsAndParsesIntoAnAccountStatus() {
    try (EmailAwesomeClient c =
        EmailAwesomeClient.builder()
            .apiKey("ea_contract_test")
            .baseUrl(PrismHarness.baseUrl())
            .build()) {
      final AccountStatus out = c.account().status();
      assertThat(out).isNotNull();
      assertThat(out.raw()).isNotNull();
    }
  }
}
