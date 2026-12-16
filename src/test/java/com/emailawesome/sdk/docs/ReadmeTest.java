package com.emailawesome.sdk.docs;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import org.junit.jupiter.api.io.TempDir;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * Docs contract: README section
 * order, first code block is async create with a callback, the realtime caveat, the bulk limit,
 * and the Javadoc phrases on create, createBulk and every realtime reference entry.
 */
class ReadmeTest {

  private static final String RECOMMENDED = "Recommended. Most accurate result.";
  private static final String CAVEAT =
      "Faster, but may be less conclusive than async validation. Use async validation when"
          + " accuracy matters.";

  /** Heading prefixes (lower case) in the order the contract requires. */
  private static final List<String> SECTION_ORDER =
      List.of(
          "install",
          "configure",
          "async validation with a callback",
          "async bulk",
          "handling the callback",
          "lists",
          "realtime validation",
          "account status",
          "errors and retries",
          "versioning");

  private static final Path BASE = Path.of(System.getProperty("basedir", "")).toAbsolutePath();
  private static final Path README = BASE.resolve("README.md");
  private static final Path MAIN = BASE.resolve("src/main/java/com/emailawesome/sdk");

  // ---- README ----

  @Test
  void readmeSectionsAppearInContractOrder() throws IOException {
    final List<String> found = new ArrayList<>();
    for (final String heading : headings(readme())) {
      final String lower = heading.toLowerCase(Locale.ROOT);
      for (final String expected : SECTION_ORDER) {
        if (lower.startsWith(expected)) {
          found.add(expected);
          break;
        }
      }
    }
    assertThat(found).containsExactlyElementsOf(SECTION_ORDER);
  }

  @Test
  void firstCodeBlockIsAsyncCreateWithCallback() throws IOException {
    final List<String> blocks = codeBlocks(readme());
    assertThat(blocks).as("README code blocks").isNotEmpty();
    final String first = blocks.get(0);
    assertThat(first).contains(".create(");
    assertThat(first.toLowerCase(Locale.ROOT)).contains("callback");
    assertThat(first.toLowerCase(Locale.ROOT)).doesNotContain("realtime");
    assertThat(first).doesNotContain("createBulk");
  }

  @Test
  void asyncExampleComesBeforeAnyRealtimeExample() throws IOException {
    final String readme = readme();
    final int async = readme.indexOf(".create(");
    final int realtime = readme.indexOf("realtime()");
    assertThat(async).as("async create example").isGreaterThanOrEqualTo(0);
    assertThat(realtime).as("realtime example").isGreaterThanOrEqualTo(0);
    assertThat(async).isLessThan(realtime);
  }

  @Test
  void realtimeSectionCarriesTheCaveat() throws IOException {
    final String section = section(readme(), "realtime validation");
    assertThat(collapse(section)).contains(CAVEAT);
  }

  @Test
  void bulkSectionMentionsTheTwoHundredEmailLimit() throws IOException {
    final String section = section(readme(), "async bulk");
    assertThat(section).containsPattern("\\b200\\b");
  }

  // ---- Javadoc source scan ----

  @Test
  void createJavadocIsMarkedRecommended() throws IOException {
    assertThat(javadocBefore("Validations.java", "public Validation create(")).contains(RECOMMENDED);
  }

  @Test
  void createBulkJavadocIsMarkedRecommended() throws IOException {
    assertThat(javadocBefore("Validations.java", "public BulkValidationResult createBulk("))
        .contains(RECOMMENDED);
  }

  @Test
  void realtimeClassJavadocCarriesTheCaveat() throws IOException {
    assertThat(javadocBefore("Realtime.java", "public final class Realtime")).contains(CAVEAT);
  }

  @Test
  void realtimeValidateJavadocCarriesTheCaveat() throws IOException {
    assertThat(javadocBefore("Realtime.java", "public RealtimeResult validate(")).contains(CAVEAT);
  }

  @Test
  void clientRealtimeAccessorJavadocCarriesTheCaveat() throws IOException {
    assertThat(javadocBefore("EmailAwesomeClient.java", "public Realtime realtime()"))
        .contains(CAVEAT);
  }

  // ---- PII, links and wire objects are never printed ----

  /** Every {@code System.out.println(...);} statement in the README code blocks. */
  private static List<String> printStatements(final String md) {
    final List<String> out = new ArrayList<>();
    final Pattern p = Pattern.compile("System\\.(?:out|err)\\.print(?:ln|f)?\\([\\s\\S]*?\\);");
    for (final String block : codeBlocks(md)) {
      final Matcher m = p.matcher(block);
      while (m.find()) {
        out.add(m.group());
      }
    }
    return out;
  }

  @Test
  void findsThePrintStatementsItIsMeantToPolice() throws IOException {
    assertThat(printStatements(readme())).isNotEmpty();
  }

  @Test
  void printsNoEmailAddress() throws IOException {
    final Pattern p =
        Pattern.compile("getEmailAddress\\b|getEmail\\b|\\bemails?\\b|\\.email\\b|[\\w.+-]+@[\\w-]+\\.[\\w.]+");
    assertThat(printStatements(readme()).stream().filter(s -> p.matcher(s).find())).isEmpty();
  }

  @Test
  void printsNoWireObject() throws IOException {
    final Pattern p = Pattern.compile("\\braw\\b|\\.raw\\(|\\brejected\\b|getRejected\\w*");
    assertThat(printStatements(readme()).stream().filter(s -> p.matcher(s).find())).isEmpty();
  }

  @Test
  void printsNoDownloadLink() throws IOException {
    final Pattern p = Pattern.compile("getDownloadLink|downloadLink|\\blink\\b");
    assertThat(printStatements(readme()).stream().filter(s -> p.matcher(s).find())).isEmpty();
  }

  // ---- callback example ----

  @Test
  void callbackExampleHandlesAFinalStatusWithNoEmailAddressStatus() throws IOException {
    final String body = section(readme(), "handling the callback");
    assertThat(body)
        .containsPattern(
            "(getEmailAddressStatus\\(\\)|verdict|\\w*[sS]tatus)\\s*(==|!=)\\s*null");
  }

  @Test
  void callbackExampleDoesNotTakePendingAsAVerdict() throws IOException {
    final String body = collapse(section(readme(), "handling the callback"));
    assertThat(body)
        .containsPattern(
            Pattern.compile(
                "PENDING[^.]*\\b(not|no)\\b[^.]*\\b(verdict|result)\\b"
                    + "|\\b(not|no)\\b[^.]*\\b(verdict|result)\\b[^.]*PENDING",
                Pattern.CASE_INSENSITIVE));
  }

  // ---- errors and retries, smoke section, timeouts ----

  @Test
  void errorsAndRetriesListsAccountStatusAmongTheSafeOperations() throws IOException {
    assertThat(collapse(section(readme(), "errors and retries")))
        .containsPattern("Safe (requests|operations) \\([^)]*account[ .]status");
  }

  @Test
  void smokeSectionSaysThereIsNoCleanupAndWhatRemains() throws IOException {
    final String readme = collapse(readme());
    assertThat(readme)
        .containsPattern(Pattern.compile("\\bsmoke\\b.*\\bno clean-?\\s?up\\b", Pattern.CASE_INSENSITIVE));
    assertThat(readme)
        .containsPattern(
            Pattern.compile(
                "\\b(leaves|left|remain)\\b[^.]*\\b(validations?|lists?)\\b"
                    + "|\\b(validations?|lists?)\\b[^.]*\\b(left|remain)\\b",
                Pattern.CASE_INSENSITIVE));
  }

  @Test
  void smokeSectionNeverDefaultsOrNamesAHost() throws IOException {
    final String readme = readme();
    assertThat(readme).contains("export EMAIL_AWESOME_API_KEY=");
    assertThat(readme).doesNotContainPattern("(?m)^\\s*EMAIL_AWESOME_API_KEY=\\S+\\s+\\./mvnw");
    assertThat(readme).doesNotContainPattern("(?m)^\\s*EMAIL_AWESOME_API_KEY=\\S+\\s+mvn");
  }

  @Test
  void timeoutWordingMatchesRealtimesFixedTimeouts() throws IOException {
    final String src = Files.readString(MAIN.resolve("Realtime.java"), StandardCharsets.UTF_8);
    final Matcher std = Pattern.compile("STANDARD_TIMEOUT = Duration\\.ofSeconds\\((\\d+)\\)").matcher(src);
    final Matcher ext = Pattern.compile("EXTENDED_TIMEOUT = Duration\\.ofSeconds\\((\\d+)\\)").matcher(src);
    assertThat(std.find()).isTrue();
    assertThat(ext.find()).isTrue();
    assertThat(collapse(section(readme(), "realtime validation")))
        .contains(ext.group(1) + " s client timeout instead of " + std.group(1) + " s");
  }

  // ---- java fences compile ----

  @TempDir Path out;

  /** Statements and imports of a fence wrapped into a class; a fence with a method is a member. */
  private static String wrap(final String fence) {
    final StringBuilder imports = new StringBuilder();
    final StringBuilder body = new StringBuilder();
    for (final String line : fence.split("\\R")) {
      (line.startsWith("import ") ? imports : body).append(line).append('\n');
    }
    final boolean member = body.toString().matches("(?s)\\s*(void|public|static)\\s.*");
    final boolean declaresClient = body.toString().contains("EmailAwesomeClient client");
    final String decl = declaresClient ? "" : "final EmailAwesomeClient client = null;\n";
    return imports
        + "import com.emailawesome.sdk.EmailAwesomeClient;\n"
        + "@SuppressWarnings(\"all\") class Snippet {\n"
        + (member
            ? body
            : "void run() throws Exception {\n" + decl + body + "\n}\n")
        + "}\n";
  }

  private static String location(final Class<?> type) throws Exception {
    return Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI()).toString();
  }

  @Test
  void everyJavaFenceCompiles() throws Exception {
    // javac runs as a child process: the module under test does not read java.compiler.
    final Path javac = Path.of(System.getProperty("java.home"), "bin", "javac");
    assertThat(javac).as("javac of the running JDK").exists();
    final List<String> fences = new ArrayList<>();
    final Matcher m = Pattern.compile("(?s)```java\\R(.*?)```").matcher(readme());
    while (m.find()) {
      fences.add(m.group(1));
    }
    assertThat(fences.size()).as("java fences").isGreaterThanOrEqualTo(8);
    final String cp =
        location(com.emailawesome.sdk.EmailAwesomeClient.class)
            + java.io.File.pathSeparator
            + location(com.fasterxml.jackson.databind.ObjectMapper.class);
    final List<String> problems = new ArrayList<>();
    for (int i = 0; i < fences.size(); i++) {
      final Path dir = Files.createDirectories(out.resolve("f" + i));
      final Path source = dir.resolve("Snippet.java");
      Files.writeString(source, wrap(fences.get(i)), StandardCharsets.UTF_8);
      final Process process =
          new ProcessBuilder(
                  javac.toString(), "-proc:none", "--release", "11", "-classpath", cp,
                  "-d", dir.toString(), source.toString())
              .redirectErrorStream(true)
              .start();
      final String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
      if (process.waitFor() != 0) {
        problems.add("fence " + (i + 1) + ": " + output);
      }
    }
    assertThat(problems).isEmpty();
  }

  // ---- callback secret from the environment, realtime timeout caveat ----

  @Test
  void noJavaFenceHardCodesABearerSecret() throws IOException {
    final Matcher m = Pattern.compile("(?s)```java\\R(.*?)```").matcher(readme());
    final Pattern literal = Pattern.compile("\"[^\"\\n]*Bearer\\s[^\"\\n]*\"");
    final List<String> bad = new ArrayList<>();
    while (m.find()) {
      if (literal.matcher(m.group(1)).find()) {
        bad.add(m.group(1));
      }
    }
    assertThat(bad).as("java fences with a hard-coded Bearer literal").isEmpty();
  }

  @Test
  void callbackExampleChecksTheHeaderAgainstAnEnvironmentSecret() throws IOException {
    final String fence = codeBlocks(section(readme(), "handling the callback")).get(0);
    assertThat(fence).contains("System.getenv(");
    assertThat(fence)
        .containsPattern("(?s)[hH]eader.*(equals|isEqual)\\(|(equals|isEqual)\\(.*[hH]eader");
    final int check = fence.indexOf("System.getenv(");
    assertThat(check).isLessThan(fence.indexOf("Callbacks.parse("));
  }

  @Test
  void callbackSecretVariableIsWebhookSecretEverywhere() throws IOException {
    final String md = readme();
    assertThat(md).contains("WEBHOOK_SECRET");
    assertThat(md).doesNotContain("EMAIL_AWESOME_CALLBACK_SECRET");
  }

  @Test
  void sendingExampleFailsFastWhenTheSecretIsUnset() throws IOException {
    // One behaviour for an unset variable: refuse loudly with the variable's name (no null header, no '').
    final Matcher m = Pattern.compile("(?s)```java\\R(.*?)```").matcher(readme());
    String sending = null;
    while (m.find()) {
      if (m.group(1).contains("x-webhook-secret") && m.group(1).contains("CreateValidationRequest")) {
        sending = m.group(1);
        break;
      }
    }
    assertThat(sending).as("fence that sets the x-webhook-secret header").isNotNull();
    assertThat(sending).containsPattern("requireNonNull\\(\\s*System\\.getenv\\(\"WEBHOOK_SECRET\"\\)");
    assertThat(sending).contains("WEBHOOK_SECRET is not set");
  }

  @Test
  void realtimeSectionSaysTheClientTimeoutDoesNotApply() throws IOException {
    assertThat(collapse(section(readme(), "realtime validation")))
        .containsPattern(
            Pattern.compile(
                "timeout[^.]{0,80}\\b(does not|do not|is not|not)\\b[^.]{0,20}\\bappl(y|ied)\\b",
                Pattern.CASE_INSENSITIVE));
  }

  // ---- helpers ----

  private static String readme() throws IOException {
    assertThat(README).as("README.md at the project root").exists();
    return Files.readString(README, StandardCharsets.UTF_8);
  }

  /** Level-2 headings (text only) outside fenced code blocks, in document order. */
  private static List<String> headings(final String md) {
    final List<String> out = new ArrayList<>();
    boolean fenced = false;
    for (final String line : md.split("\\R")) {
      if (line.stripLeading().startsWith("```")) {
        fenced = !fenced;
      } else if (!fenced && line.startsWith("## ")) {
        out.add(line.substring(3).strip());
      }
    }
    return out;
  }

  /** Body of the first level-2 section whose heading starts with the prefix; empty if absent. */
  private static String section(final String md, final String prefix) {
    final StringBuilder body = new StringBuilder();
    boolean fenced = false;
    boolean inside = false;
    for (final String line : md.split("\\R")) {
      if (line.stripLeading().startsWith("```")) {
        fenced = !fenced;
      } else if (!fenced && line.startsWith("## ")) {
        if (inside) {
          break;
        }
        inside = line.substring(3).strip().toLowerCase(Locale.ROOT).startsWith(prefix);
        continue;
      }
      if (inside) {
        body.append(line).append('\n');
      }
    }
    assertThat(body.toString()).as("README section '%s'", prefix).isNotBlank();
    return body.toString();
  }

  /** Contents of fenced code blocks, in document order. */
  private static List<String> codeBlocks(final String md) {
    final List<String> out = new ArrayList<>();
    StringBuilder current = null;
    for (final String line : md.split("\\R")) {
      if (line.stripLeading().startsWith("```")) {
        if (current == null) {
          current = new StringBuilder();
        } else {
          out.add(current.toString());
          current = null;
        }
      } else if (current != null) {
        current.append(line).append('\n');
      }
    }
    return out;
  }

  /** The Javadoc comment directly before the declaration, with comment markup collapsed. */
  private static String javadocBefore(final String file, final String declaration)
      throws IOException {
    final Path path = MAIN.resolve(file);
    assertThat(path).exists();
    final String src = Files.readString(path, StandardCharsets.UTF_8);
    final int at = src.indexOf(declaration);
    assertThat(at).as("declaration '%s' in %s", declaration, file).isGreaterThanOrEqualTo(0);
    final Matcher m =
        Pattern.compile("/\\*\\*((?:(?!\\*/).)*?)\\*/\\s*(?:@\\w+(?:\\([^)]*\\))?\\s*)*$", Pattern.DOTALL)
            .matcher(src.substring(0, at));
    assertThat(m.find()).as("Javadoc before '%s'", declaration).isTrue();
    return collapse(m.group(1).replaceAll("(?m)^\\s*\\*", " "));
  }

  private static String collapse(final String text) {
    return text.replaceAll("\\s+", " ").strip();
  }
}
