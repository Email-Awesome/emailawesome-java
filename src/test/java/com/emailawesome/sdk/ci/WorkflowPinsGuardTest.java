package com.emailawesome.sdk.ci;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The pin guard itself must fail closed. Every {@code uses} key is checked or reported. */
class WorkflowPinsGuardTest {

  private static final String SHA = "0123456789abcdef0123456789abcdef01234567";

  /** A complete workflow whose single job has the given step lines (indented six spaces by the caller). */
  private static String wf(final String steps) {
    return "on: push\njobs:\n  j:\n    runs-on: ubuntu-latest\n    steps:\n" + steps;
  }

  @Test
  void aPinnedBareUseIsAcceptedWithItsVersion() {
    final WorkflowPins.Parsed p =
        WorkflowPins.parse(wf("      - uses: actions/checkout@" + SHA + " # v7.0.1\n"));
    assertThat(p.problems).isEmpty();
    assertThat(p.uses).hasSize(1);
    assertThat(p.uses.get(0).action).isEqualTo("actions/checkout");
    assertThat(p.uses.get(0).ref).isEqualTo(SHA);
    assertThat(p.uses.get(0).version).isEqualTo("v7.0.1");
  }

  @Test
  void aMultiWordCommentGivesItsFirstTokenAsTheVersion() {
    final WorkflowPins.Parsed p =
        WorkflowPins.parse(wf("      - uses: actions/checkout@" + SHA + " # v7.0.1 (latest)\n"));
    assertThat(p.problems).isEmpty();
    assertThat(p.uses).hasSize(1);
    assertThat(p.uses.get(0).version).isEqualTo("v7.0.1");
  }

  @Test
  void aReusableWorkflowUseIsCheckedLikeAStepUse() {
    final String ok = "on: push\njobs:\n  j:\n    uses: o/r/.github/workflows/w.yml@" + SHA + " # v1\n";
    final WorkflowPins.Parsed good = WorkflowPins.parse(ok);
    assertThat(good.problems).isEmpty();
    assertThat(good.uses).hasSize(1);
    final WorkflowPins.Parsed bad =
        WorkflowPins.parse("on: push\njobs:\n  j:\n    uses: o/r/.github/workflows/w.yml@main\n");
    assertThat(bad.uses).hasSize(1);
    assertThat(bad.problems).hasSize(1);
  }

  @Test
  void quotedValuesAreChecked() {
    final WorkflowPins.Parsed p =
        WorkflowPins.parse(
            wf(
                "      - uses: \"actions/checkout@v4\"\n      - uses: 'evil/act@main'\n"
                    + "      - uses: \"a/b@" + SHA + "\" # v1\n"));
    assertThat(p.uses).hasSize(3);
    assertThat(p.problems).hasSize(2);
  }

  @Test
  void quotedKeysAreChecked() {
    final WorkflowPins.Parsed p =
        WorkflowPins.parse(wf("      - \"uses\": x/y@main\n      - 'uses': x/z@main\n"));
    assertThat(p.uses).hasSize(2);
    assertThat(p.problems).hasSize(2);
  }

  @Test
  void flowStyleMapsAndSequencesAreChecked() {
    final WorkflowPins.Parsed p =
        WorkflowPins.parse(
            wf(
                "      - { uses: x/one@main }\n"
                    + "      - { name: n, with: { k: v }, uses: x/two@main }\n")
                + "  k:\n    steps: [{uses: x/three@main}, {uses: x/four@main}]\n");
    assertThat(p.uses.stream().map(u -> u.action).collect(Collectors.toList()))
        .containsExactly("x/one", "x/two", "x/three", "x/four");
    assertThat(p.problems).hasSize(4);
  }

  @Test
  void aFullShaWithoutAVersionCommentIsAProblem() {
    final WorkflowPins.Parsed p = WorkflowPins.parse(wf("      - uses: actions/checkout@" + SHA + "\n"));
    assertThat(p.problems).hasSize(1);
  }

  @Test
  void aTagOrBranchRefIsAProblemEvenWithAComment() {
    final WorkflowPins.Parsed p = WorkflowPins.parse(wf("      - uses: actions/checkout@v4 # v4\n"));
    assertThat(p.problems).hasSize(1);
  }

  @Test
  void anUnreadableValueIsAProblem() {
    final WorkflowPins.Parsed p =
        WorkflowPins.parse(
            wf(
                "      - uses: ${{ matrix.action }}\n      - uses:\n      - uses: ./local\n"
                    + "      - uses: docker://alpine:3\n"));
    assertThat(p.problems).hasSize(4);
  }

  @Test
  void commentsAndQuotedTextAreNotUsesKeys() {
    final WorkflowPins.Parsed p =
        WorkflowPins.parse(
            wf(
                "      # - uses: x/y@main\n      - run: 'echo \"uses: x/y@main\"'\n"
                    + "      - name: 'uses: x/y@main'\n"));
    assertThat(p.uses).isEmpty();
    assertThat(p.problems).isEmpty();
  }

  @Test
  void anEscapedQuotedKeyIsStillAUsesKey() {
    final WorkflowPins.Parsed p = WorkflowPins.parse(wf("      - \"u\\x73es\": evil/act@main\n"));
    assertThat(p.problems).isNotEmpty();
  }

  @Test
  void anApostropheOrQuoteInAPlainScalarDoesNotHideAUsesKey() {
    final WorkflowPins.Parsed a = WorkflowPins.parse(wf("      - { name: Bob's step, uses: evil/act@main }\n"));
    assertThat(a.uses).hasSize(1);
    assertThat(a.problems).isNotEmpty();
    final WorkflowPins.Parsed b = WorkflowPins.parse(wf("      - { name: say\"hi, uses: x/y@main }\n"));
    assertThat(b.uses).hasSize(1);
    assertThat(b.problems).isNotEmpty();
  }

  @Test
  void anExplicitKeyIsStillAUsesKey() {
    final WorkflowPins.Parsed p = WorkflowPins.parse(wf("      - ? uses\n        : evil/act@main\n"));
    assertThat(p.uses).hasSize(1);
    assertThat(p.problems).isNotEmpty();
  }

  @Test
  void anchorsAndAliasesAreRejected() {
    final String text =
        "on: push\njobs:\n  a:\n    runs-on: x\n    strategy:\n      matrix:\n        include:\n"
            + "          - &s\n            - uses: actions/checkout@" + SHA + " # v1\n"
            + "    steps: *s\n";
    assertThat(WorkflowPins.parse(text).problems).isNotEmpty();
  }

  @Test
  void aMergeKeyIsRejected() {
    final String text =
        "on: push\njobs:\n  j:\n    runs-on: x\n    steps:\n      - <<: { uses: x/y@main }\n";
    assertThat(WorkflowPins.parse(text).problems).isNotEmpty();
  }

  @Test
  void invalidYamlIsAProblem() {
    assertThat(WorkflowPins.parse("jobs: [unclosed\n").problems).isNotEmpty();
    assertThat(WorkflowPins.parse(wf("      - uses: a/b@" + SHA + "\n  \tbad: [\n")).problems).isNotEmpty();
  }

  @Test
  void aDuplicateOrNonStringUsesIsAProblem() {
    assertThat(
            WorkflowPins.parse(wf("      - uses: a/b@" + SHA + " # v1\n        uses: x/y@main\n")).problems)
        .isNotEmpty();
    assertThat(WorkflowPins.parse(wf("      - uses: 123\n")).problems).isNotEmpty();
    assertThat(WorkflowPins.parse(wf("      - uses: [a/b@main]\n")).problems).isNotEmpty();
  }

  @Test
  void aSecondDocumentIsAProblem() {
    assertThat(WorkflowPins.parse(wf("      - run: x\n") + "---\n" + wf("      - uses: x/y@main\n")).problems)
        .isNotEmpty();
  }

  @Test
  void yamlAndYmlFilesAreBothRead(@TempDir final Path dir) throws IOException {
    Files.writeString(dir.resolve("a.yml"), "x");
    Files.writeString(dir.resolve("b.yaml"), "x");
    Files.writeString(dir.resolve("c.md"), "x");
    assertThat(WorkflowPins.files(dir).stream().map(f -> f.getFileName().toString()).collect(Collectors.toList()))
        .containsExactly("a.yml", "b.yaml");
  }
}
