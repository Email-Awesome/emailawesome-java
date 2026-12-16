package com.emailawesome.sdk;

import java.io.IOException;
import java.io.InputStream;
import java.util.Properties;

/** SDK version, read from the Maven-filtered {@code version.properties} resource. */
final class Version {
  static final String VALUE = load();

  private Version() {}

  private static String load() {
    final Properties props = new Properties();
    try (InputStream in = Version.class.getResourceAsStream("version.properties")) {
      if (in != null) {
        props.load(in);
      }
    } catch (IOException e) {
      // fall through to the default
    }
    return props.getProperty("version", "0.0.0-unknown");
  }
}
