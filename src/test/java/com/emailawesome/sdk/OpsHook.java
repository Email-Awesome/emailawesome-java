package com.emailawesome.sdk;

/**
 * Test-side switch for the redaction OPS counter. The
 * counter is off by default; tests that read {@code Redactor.OPS} turn it on first. The counter is
 * process-wide, so tests that use it must not run in parallel.
 */
final class OpsHook {
  private OpsHook() {}

  static void enable() {
    Redactor.setOpsEnabled(true);
  }

  static void disable() {
    Redactor.setOpsEnabled(false);
  }
}
