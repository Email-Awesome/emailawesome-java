package com.emailawesome.sdk.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

/** Models reads model.Access reflectively, so shrinkers and native-image need rules for it. */
class ModelsLoadTest {

  @Test
  void aMissingAccessClassGivesAClearErrorNotABareReflectiveException() {
    assertThatThrownBy(() -> Models.load("com.emailawesome.sdk.model.NoSuchAccess"))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("com.emailawesome.sdk.model.NoSuchAccess")
        .hasMessageContaining("proguard")
        .hasMessageContaining("native-image");
  }

  /** Not a ModelAccess: its factory hands back a String. */
  static final class NotAccess {
    private NotAccess() {}

    static Object instance() {
      return "not an accessor";
    }
  }

  @Test
  void theErrorNamesTheClassThatWasAskedFor() {
    assertThatThrownBy(() -> Models.load("com.emailawesome.sdk.model.NoSuchAccess"))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("com.emailawesome.sdk.model.NoSuchAccess");
  }

  @Test
  void aFactoryThatReturnsTheWrongTypeIsWrappedWithTheSameGuidance() {
    assertThatThrownBy(() -> Models.load(NotAccess.class.getName()))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining(NotAccess.class.getName())
        .hasMessageContaining("proguard")
        .hasCauseInstanceOf(ClassCastException.class);
  }

  @Test
  void theNormalLoadStillWorks() {
    assertThat(Models.load("com.emailawesome.sdk.model.Access")).isNotNull();
  }

  private static String resource(final String path) throws IOException {
    try (InputStream in = ModelsLoadTest.class.getClassLoader().getResourceAsStream(path)) {
      assertThat(in).as(path).isNotNull();
      return new String(in.readAllBytes(), StandardCharsets.UTF_8);
    }
  }

  @Test
  void proguardRulesKeepTheAccessClassAndItsInstanceFactory() throws IOException {
    final String rules = resource("META-INF/proguard/emailawesome.pro");
    assertThat(rules).containsPattern("-keep\\s+class\\s+com\\.emailawesome\\.sdk\\.model\\.Access\\b");
    assertThat(rules).contains("instance()");
  }

  @Test
  void nativeImageReflectConfigRegistersTheAccessFactory() throws IOException {
    final JsonNode root =
        new ObjectMapper()
            .readTree(resource("META-INF/native-image/com.emailawesome/emailawesome-java/reflect-config.json"));
    assertThat(root.isArray()).isTrue();
    boolean found = false;
    for (final JsonNode entry : root) {
      if ("com.emailawesome.sdk.model.Access".equals(entry.path("name").asText())) {
        found = true;
        assertThat(entry.path("methods").toString()).contains("\"name\":\"instance\"");
      }
    }
    assertThat(found).as("reflect-config entry for model.Access").isTrue();
  }
}
