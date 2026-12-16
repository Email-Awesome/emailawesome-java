package com.emailawesome.sdk.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Defence in depth: the multipart builder itself refuses a CR or LF in a plain field value or a
 * part content type, so a caller that skipped its own checks cannot inject extra parts or headers.
 */
class MultipartHeaderInjectionTest {

  @ParameterizedTest(name = "field value {0}")
  @ValueSource(strings = {"a\rb", "a\nb", "a\r\nb", "\n"})
  void aFieldValueWithALineBreakIsRefused(final String value) {
    assertThatThrownBy(() -> new Multipart().field("contact_list_id", value))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @ParameterizedTest(name = "content type {0}")
  @ValueSource(strings = {"text/csv\r\nX-Evil: 1", "text/csv\nX", "\r"})
  void aContentTypeWithALineBreakIsRefused(final String contentType) {
    assertThatThrownBy(
            () ->
                new Multipart()
                    .file("file", "a.csv", contentType, new ByteArrayInputStream(new byte[0])))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @ParameterizedTest(name = "value {0}")
  @ValueSource(strings = {"", "plain", "with space", "tab\there", "unicode é"})
  void ordinaryValuesStillWork(final String value) {
    assertThat(new Multipart().field("x", value)).isNotNull();
  }
}
