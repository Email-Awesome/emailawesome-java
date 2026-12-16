package com.emailawesome.sdk;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.emailawesome.sdk.errors.CallbackParseException;
import com.emailawesome.sdk.errors.EmailAwesomeException;
import com.emailawesome.sdk.model.EmailAddressStatus;
import com.emailawesome.sdk.model.Validation;
import com.emailawesome.sdk.model.ValidationStatus;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Interface that the implementation must provide:
 *
 * <pre>
 * com.emailawesome.sdk.Callbacks (final, public static):
 *   Validation parse(String), parse(byte[]), parse(InputStream)
 * com.emailawesome.sdk.errors.CallbackParseException extends EmailAwesomeException (unchecked):
 *   fixed message, no cause, never quotes the body.
 * </pre>
 */
class CallbacksTest {

  private static final String WIRE =
      "{\"id\":\"v-9\",\"status\":\"COMPLETE\",\"email_address\":\"jane@example.com\","
          + "\"email_address_status\":\"VALID\",\"creation_date\":\"2026-11-01T10:00:00Z\","
          + "\"last_modification_date\":\"2026-11-01T10:00:05Z\"}";

  private static void assertParsed(Validation v) {
    assertThat(v.getId()).isEqualTo("v-9");
    assertThat(v.getStatus()).isEqualTo(ValidationStatus.COMPLETE);
    assertThat(v.getEmailAddress()).isEqualTo("jane@example.com");
    assertThat(v.getEmailAddressStatus()).isEqualTo(EmailAddressStatus.VALID);
    assertThat(v.getCreationDate()).isEqualTo("2026-11-01T10:00:00Z");
    assertThat(v.getLastModificationDate()).isEqualTo("2026-11-01T10:00:05Z");
  }

  @Test
  void acceptsAString() {
    assertParsed(Callbacks.parse(WIRE));
  }

  @Test
  void acceptsBytes() {
    assertParsed(Callbacks.parse(WIRE.getBytes(StandardCharsets.UTF_8)));
  }

  @Test
  void acceptsAnInputStream() {
    assertParsed(
        Callbacks.parse(new ByteArrayInputStream(WIRE.getBytes(StandardCharsets.UTF_8))));
  }

  @Test
  void preservesUnknownFieldsAndUnknownStatusValues() {
    final Validation v =
        Callbacks.parse(
            WIRE.replace("\"COMPLETE\"", "\"FUTURE_STATUS\"")
                .replace("}", ",\"extra_thing\":{\"a\":1}}"));
    assertThat(v.getStatus().raw()).isEqualTo("FUTURE_STATUS");
    assertThat(v.raw()).containsKey("extra_thing");
    assertThat(v.raw().get("extra_thing").toString()).contains("a=1");
  }

  @Test
  void rejectedInsufficientCreditsIsAStatusNotAnError() {
    assertThat(
            Callbacks.parse(WIRE.replace("\"COMPLETE\"", "\"REJECTED_INSUFFICIENT_CREDITS\""))
                .getStatus())
        .isEqualTo(ValidationStatus.REJECTED_INSUFFICIENT_CREDITS);
  }

  @ParameterizedTest
  @ValueSource(strings = {"{not json", "", "[1,2]", "null", "42", "\"str\""})
  void malformedStringThrowsCallbackParseException(String body) {
    assertThatThrownBy(() -> Callbacks.parse(body)).isInstanceOf(CallbackParseException.class);
  }

  @Test
  void malformedBytesNullAndFailingStreamThrowCallbackParseException() {
    assertThatThrownBy(() -> Callbacks.parse(new byte[] {(byte) 0xff, (byte) 0xfe, '{'}))
        .isInstanceOf(CallbackParseException.class);
    assertThatThrownBy(() -> Callbacks.parse((String) null))
        .isInstanceOf(CallbackParseException.class);
    assertThatThrownBy(() -> Callbacks.parse((byte[]) null))
        .isInstanceOf(CallbackParseException.class);
    assertThatThrownBy(() -> Callbacks.parse((InputStream) null))
        .isInstanceOf(CallbackParseException.class);
    final InputStream failing =
        new InputStream() {
          @Override
          public int read() throws IOException {
            throw new IOException("boom jane@x.com");
          }
        };
    assertThatThrownBy(() -> Callbacks.parse(failing))
        .isInstanceOf(CallbackParseException.class)
        .hasNoCause()
        .satisfies(e -> assertThat(e.toString()).doesNotContain("jane@x.com"));
  }

  @Test
  void isUncheckedAndAnEmailAwesomeException() {
    assertThat(RuntimeException.class).isAssignableFrom(CallbackParseException.class);
    assertThat(EmailAwesomeException.class).isAssignableFrom(CallbackParseException.class);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "{\"email_address\":\"jane@x.com\",",
        "{\"email_address\":\"jane@x.com",
        "{\"email_address\":\"jane@x.com\"} trailing-body-text",
        "[\"jane@x.com\", 1",
        "{\"email_address\":\"jane@x.com\",\"id\":}"
      })
  void neverLeaksPiiFromMalformedInput(String body) {
    String fixedMessage = null;
    for (final Object input :
        new Object[] {
          body,
          body.getBytes(StandardCharsets.UTF_8),
          new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8))
        }) {
      CallbackParseException caught = null;
      try {
        if (input instanceof String) {
          Callbacks.parse((String) input);
        } else if (input instanceof byte[]) {
          Callbacks.parse((byte[]) input);
        } else {
          Callbacks.parse((InputStream) input);
        }
      } catch (CallbackParseException e) {
        caught = e;
      }
      assertThat(caught).isNotNull();
      assertThat(caught.getCause()).isNull();
      assertThat(caught.getSuppressed()).isEmpty();
      for (final String surface : new String[] {caught.getMessage(), caught.toString()}) {
        assertThat(surface)
            .doesNotContain("jane@x.com")
            .doesNotContain("email_address")
            .doesNotContain("trailing-body-text");
      }
      if (fixedMessage == null) {
        fixedMessage = caught.getMessage();
      }
      assertThat(caught.getMessage()).isEqualTo(fixedMessage);
    }
    assertThat(new CallbackParseException().getMessage()).isEqualTo(fixedMessage);
  }
}
