package com.emailawesome.sdk.smoke;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.fail;

import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Smoke-suite guard (there is no pre-production host, so the base URL is required and
 * never defaulted). {@code SmokeEnv.check(Map)} in this package refuses an unsafe or incomplete
 * environment before any request; the live smoke checks assert real values. The guard is reached
 * by reflection so this class compiles before the guard exists.
 */
class SmokeGuardTest {

  private static final String KEY = "test-key-not-real";
  private static final Path BASE = Path.of(System.getProperty("basedir", "")).toAbsolutePath();

  /** Calls SmokeEnv.check(env); unwraps the refusal. A missing guard fails the test. */
  private static void check(final Map<String, String> env) {
    final Method method;
    try {
      method =
          Class.forName("com.emailawesome.sdk.smoke.SmokeEnv").getDeclaredMethod("check", Map.class);
      method.setAccessible(true);
    } catch (final ReflectiveOperationException e) {
      fail("SmokeEnv.check(Map<String, String>) does not exist yet: " + e);
      return;
    }
    try {
      method.invoke(null, env);
    } catch (final InvocationTargetException e) {
      if (e.getCause() instanceof RuntimeException) {
        throw (RuntimeException) e.getCause();
      }
      throw new IllegalStateException(e.getCause());
    } catch (final IllegalAccessException e) {
      throw new IllegalStateException(e);
    }
  }

  private static Map<String, String> env(final String baseUrl) {
    final Map<String, String> env = new HashMap<>();
    env.put("EMAIL_AWESOME_API_KEY", KEY);
    if (baseUrl != null) {
      env.put("EMAIL_AWESOME_BASE_URL", baseUrl);
    }
    return env;
  }

  /** The production host, taken from the vendored OpenAPI document's servers. */
  private static String productionHost() throws IOException {
    final String yaml =
        Files.readString(BASE.resolve("openapi/public-sdk-v1.yaml"), StandardCharsets.UTF_8);
    final Matcher m = Pattern.compile("(?m)^servers:\\s*\\R-\\s*url:\\s*(\\S+)").matcher(yaml);
    assertThat(m.find()).as("servers url in openapi/public-sdk-v1.yaml").isTrue();
    return URI.create(m.group(1)).getHost();
  }

  @Test
  void acceptsAnHttpsNonProductionBaseUrl() {
    check(env("https://smoke.example.test"));
  }

  @ParameterizedTest
  @ValueSource(strings = {"  ", ""})
  void refusesBlankBaseUrl(final String value) {
    assertThatThrownBy(() -> check(env(value))).hasMessageContaining("EMAIL_AWESOME_BASE_URL");
  }

  @Test
  void refusesToRunWithoutTheBaseUrl() {
    assertThatThrownBy(() -> check(env(null))).hasMessageContaining("EMAIL_AWESOME_BASE_URL");
  }

  @Test
  void refusesToRunWithoutTheApiKey() {
    final Map<String, String> env = new HashMap<>();
    env.put("EMAIL_AWESOME_BASE_URL", "https://smoke.example.test");
    assertThatThrownBy(() -> check(env)).hasMessageContaining("EMAIL_AWESOME_API_KEY");
  }

  @ParameterizedTest
  @ValueSource(strings = {"http://smoke.example.test", "ftp://smoke.example.test"})
  void refusesANonHttpsBaseUrl(final String url) {
    assertThatThrownBy(() -> check(env(url))).hasMessageContaining("https");
  }

  @Test
  void refusesTheProductionHostInEveryForm() throws IOException {
    final String host = productionHost();
    final String[] forms = {
      "https://" + host,
      "https://" + host.toUpperCase(java.util.Locale.ROOT),
      "https://" + host + ".",
      "https://" + host + "...",
      "https://" + host.toUpperCase(java.util.Locale.ROOT) + "./api",
      "https://" + host + ":443",
      "https://user:pw@" + host,
      "https://" + host + "?x=1",
      "https://" + host + "#frag",
      "  https://" + host + "  ",
    };
    for (final String form : forms) {
      assertThatThrownBy(() -> check(env(form)))
          .as("production host form %s", form)
          .hasMessageMatching("(?is).*production.*");
    }
  }

  @Test
  void neverPrintsTheApiKeyInARefusal() {
    assertThatThrownBy(() -> check(env("http://smoke.example.test")))
        .hasMessageContaining("https")
        .hasMessageNotContaining(KEY);
    assertThatThrownBy(() -> check(env(null)))
        .hasMessageContaining("EMAIL_AWESOME_BASE_URL")
        .hasMessageNotContaining(KEY);
  }

  @ParameterizedTest(name = "unparseable base URL: {0}")
  @ValueSource(strings = {"https://[::1", "https://", "https:///path", "not a url", "https://:443"})
  void refusesAnUnparseableBaseUrlCleanly(final String url) {
    assertThatThrownBy(() -> check(env(url)))
        .isInstanceOf(RuntimeException.class)
        .hasMessageContaining("EMAIL_AWESOME_BASE_URL")
        .hasMessageNotContaining(KEY);
  }

  @ParameterizedTest(name = "refusal never echoes the key: {0}")
  @ValueSource(strings = {"http://smoke.example.test", "https://[::1", "https://api.emailawesome.com"})
  void everyRefusalOmitsTheKeyAndTheUrl(final String url) {
    assertThatThrownBy(() -> check(env(url)))
        .hasMessageNotContaining(KEY)
        .hasMessageNotContaining(url);
  }

  @ParameterizedTest(name = "refuses a base URL carrying userinfo: {0}")
  @ValueSource(strings = {"https://user:pass@smoke.example.test", "https://user@smoke.example.test"})
  void refusesABaseUrlCarryingUserinfoWithoutNamingIt(final String url) {
    assertThatThrownBy(() -> check(env(url)))
        .isInstanceOf(RuntimeException.class)
        .hasMessageContaining("EMAIL_AWESOME_BASE_URL")
        .hasMessageContaining("credentials")
        .hasMessageNotContaining("user")
        .hasMessageNotContaining("pass")
        .hasMessageNotContaining(KEY);
  }

  // ---- live smoke checks (source scan) ----

  private static String liveSmoke() throws IOException {
    return Files.readString(
        BASE.resolve("src/test/java/com/emailawesome/sdk/smoke/LiveSmokeTest.java"),
        StandardCharsets.UTF_8);
  }

  @Test
  void liveSmokeAssertsIdsAreNonEmptyStrings() throws IOException {
    final String src = liveSmoke();
    assertThat(src).containsPattern("validation\\.getId\\(\\)\\)\\s*\\.isNot(Empty|Blank)\\(\\)");
    assertThat(src).containsPattern("list\\.getId\\(\\)\\)\\s*\\.isNot(Empty|Blank)\\(\\)");
  }

  @Test
  void liveSmokeAllowsANullBalance() throws IOException {
    final String src = liveSmoke();
    assertThat(src).doesNotContainPattern("getBalance\\(\\)\\)\\s*\\.isNotNull\\(\\)");
    assertThat(src).containsPattern("(?is)balance.{0,200}null");
  }

  @Test
  void liveSmokeUsesTheGuardAndNeverDefaultsTheBaseUrl() throws IOException {
    final String src = liveSmoke();
    assertThat(src).contains("SmokeEnv.check(");
    assertThat(src).doesNotContain(productionHost());
    assertThat(src).doesNotContainPattern("EMAIL_AWESOME_BASE_URL\"\\)\\s*(\\?\\?|\\|\\|)");
  }
}
