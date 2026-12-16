package com.emailawesome.sdk.internal;

import com.emailawesome.sdk.model.AccountStatus;
import com.emailawesome.sdk.model.BulkValidationResult;
import com.emailawesome.sdk.model.ListExport;
import com.emailawesome.sdk.model.RealtimeResult;
import com.emailawesome.sdk.model.Subscription;
import com.emailawesome.sdk.model.Validation;
import com.emailawesome.sdk.model.ValidationList;
import com.emailawesome.sdk.model.ValidationListDetails;
import java.util.Map;

/** Internal: model construction hook implemented inside the model package. Not public API. */
public interface ModelAccess {
  Validation validation(Map<String, Object> wire);

  BulkValidationResult bulk(Map<String, Object> wire);

  RealtimeResult realtime(Map<String, Object> wire);

  ValidationList validationList(Map<String, Object> wire);

  ValidationListDetails listDetails(Map<String, Object> wire);

  ListExport listExport(Map<String, Object> wire);

  AccountStatus accountStatus(Map<String, Object> wire);

  Subscription subscription(Map<String, Object> wire);
}
