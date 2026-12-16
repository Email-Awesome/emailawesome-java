package com.emailawesome.sdk.internal;

import com.emailawesome.sdk.model.AccountStatus;
import com.emailawesome.sdk.model.BulkValidationResult;
import com.emailawesome.sdk.model.ListExport;
import com.emailawesome.sdk.model.RealtimeResult;
import com.emailawesome.sdk.model.Subscription;
import com.emailawesome.sdk.model.Validation;
import com.emailawesome.sdk.model.ValidationList;
import com.emailawesome.sdk.model.ValidationListDetails;
import java.lang.reflect.Method;
import java.util.Map;

/**
 * Internal factory for the wire-built result models. The {@code internal} package is not exported
 * from the module, so this is not part of the public API.
 */
public final class Models {
  private static final ModelAccess ACCESS = load("com.emailawesome.sdk.model.Access");

  private Models() {}

  /**
   * Obtains the SDK's own accessor. It is read reflectively from the model package, so no public
   * registration entry point exists that classpath code could use to install a substitute.
   */
  static ModelAccess load(final String className) {
    try {
      final Class<?> type =
          Class.forName(className, true, Models.class.getClassLoader());
      final Method factory = type.getDeclaredMethod("instance");
      factory.setAccessible(true);
      return (ModelAccess) factory.invoke(null);
    } catch (ReflectiveOperationException
        | SecurityException
        | ClassCastException
        | LinkageError e) {
      throw new IllegalStateException(
          "Cannot load "
              + className
              + " reflectively. If the application is shrunk or compiled to a native image, include"
              + " the SDK's META-INF/proguard/emailawesome.pro or"
              + " META-INF/native-image/com.emailawesome/emailawesome-java/"
              + "reflect-config.json rules.",
          e);
    }
  }

  public static Validation validation(Map<String, Object> wire) {
    return ACCESS.validation(wire);
  }

  public static BulkValidationResult bulk(Map<String, Object> wire) {
    return ACCESS.bulk(wire);
  }

  public static RealtimeResult realtime(Map<String, Object> wire) {
    return ACCESS.realtime(wire);
  }

  public static ValidationList validationList(Map<String, Object> wire) {
    return ACCESS.validationList(wire);
  }

  public static ValidationListDetails listDetails(Map<String, Object> wire) {
    return ACCESS.listDetails(wire);
  }

  public static ListExport listExport(Map<String, Object> wire) {
    return ACCESS.listExport(wire);
  }

  public static AccountStatus accountStatus(Map<String, Object> wire) {
    return ACCESS.accountStatus(wire);
  }

  public static Subscription subscription(Map<String, Object> wire) {
    return ACCESS.subscription(wire);
  }
}
