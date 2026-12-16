package com.emailawesome.sdk.model;

import com.emailawesome.sdk.internal.ModelAccess;
import java.util.Map;

/** Bridges the non-exported {@code internal} package to the package-private model factories. */
final class Access implements ModelAccess {
  private static final Access INSTANCE = new Access();

  private Access() {}

  /** Read reflectively, once, by {@code internal.Models}; there is no public registration. */
  static ModelAccess instance() {
    return INSTANCE;
  }

  @Override
  public Validation validation(Map<String, Object> wire) {
    return Validation.of(wire);
  }

  @Override
  public BulkValidationResult bulk(Map<String, Object> wire) {
    return BulkValidationResult.of(wire);
  }

  @Override
  public RealtimeResult realtime(Map<String, Object> wire) {
    return RealtimeResult.of(wire);
  }

  @Override
  public ValidationList validationList(Map<String, Object> wire) {
    return ValidationList.of(wire);
  }

  @Override
  public ValidationListDetails listDetails(Map<String, Object> wire) {
    return ValidationListDetails.of(wire);
  }

  @Override
  public ListExport listExport(Map<String, Object> wire) {
    return ListExport.of(wire);
  }

  @Override
  public AccountStatus accountStatus(Map<String, Object> wire) {
    return AccountStatus.of(wire);
  }

  @Override
  public Subscription subscription(Map<String, Object> wire) {
    return Subscription.of(wire);
  }
}
