package com.emailawesome.sdk;

import static org.assertj.core.api.Assertions.assertThat;

import com.emailawesome.sdk.errors.ApiException;
import com.fasterxml.jackson.core.JsonEncoding;
import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.core.io.IOContext;
import java.io.IOException;
import java.io.OutputStream;
import java.io.Writer;
import org.junit.jupiter.api.Test;

/**
 * Case (7): when rendering the redacted tree throws, rawBody is "" while messages and codes
 * (derived from the redacted tree) stay populated. Uses the package-private
 * ErrorMapper(Redactor, JsonFactory) seam, which supplies the factory used for rendering.
 */
class ErrorMapperRenderFailureTest {

  /** A factory whose generators cannot be created, so any rendering throws IOException. */
  private static final class FailingFactory extends JsonFactory {
    private static final long serialVersionUID = 1L;

    @Override
    protected JsonGenerator _createGenerator(Writer out, IOContext ctxt) throws IOException {
      throw new IOException("render failed");
    }

    @Override
    protected JsonGenerator _createUTF8Generator(OutputStream out, IOContext ctxt)
        throws IOException {
      throw new IOException("render failed");
    }

    @Override
    public JsonGenerator createGenerator(OutputStream out, JsonEncoding enc) throws IOException {
      throw new IOException("render failed");
    }

    @Override
    public JsonGenerator createGenerator(Writer w) throws IOException {
      throw new IOException("render failed");
    }
  }

  @Test
  void rawBodyIsEmptyWhenRenderingThrowsButMessagesAndCodesAreKeptAndRedacted() {
    final ErrorMapper mapper = new ErrorMapper(new Redactor("ea_test_key_123"), new FailingFactory());
    final String body =
        "{\"errors\":[{\"code\":\"bad_thing\",\"message\":\"saw ea_test_key_123 and a@x.com\"}]}";
    final ApiException e = mapper.map(400, body, null);
    assertThat(e.rawBody()).isEmpty();
    assertThat(e.codes()).containsExactly("bad_thing");
    assertThat(e.messages()).hasSize(1);
    assertThat(e.messages().get(0)).doesNotContain("ea_test_key_123").doesNotContain("a@x.com");
    assertThat(e.getMessage()).doesNotContain("ea_test_key_123");
  }
}
