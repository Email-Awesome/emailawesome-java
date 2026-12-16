package com.emailawesome.sdk;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.Locale;
import org.junit.jupiter.api.Test;

/** No git-tracked file in this repo may mention "staging" (case-insensitive). */
class NoStagingTest {

  private static final String SELF = "src/test/java/com/emailawesome/sdk/NoStagingTest.java";

  private static Path repoRoot() throws IOException, InterruptedException {
    Path dir = Path.of("").toAbsolutePath();
    while (dir != null && !Files.exists(dir.resolve(".git"))) {
      dir = dir.getParent();
    }
    assertThat(dir).as("git repository root").isNotNull();
    return dir;
  }

  private static List<String> trackedFiles(Path root) throws IOException, InterruptedException {
    Process p = new ProcessBuilder("git", "ls-files", "-z").directory(root.toFile()).start();
    // Drain stderr concurrently so a chatty git cannot block on a full pipe.
    CompletableFuture<byte[]> err =
        CompletableFuture.supplyAsync(
            () -> {
              try {
                return p.getErrorStream().readAllBytes();
              } catch (IOException e) {
                return new byte[0];
              }
            });
    byte[] out = p.getInputStream().readAllBytes();
    int exit = p.waitFor();
    String stderr = new String(err.join(), StandardCharsets.UTF_8);
    assertThat(exit).as("git ls-files exit code, stderr: " + stderr).isZero();
    List<String> files = new ArrayList<>();
    for (String f : new String(out, StandardCharsets.UTF_8).split("\0")) {
      if (!f.isEmpty() && !f.equals(SELF)) {
        files.add(f);
      }
    }
    return files;
  }

  @Test
  void gitFileListIsNotEmpty() throws Exception {
    assertThat(trackedFiles(repoRoot())).isNotEmpty();
  }

  @Test
  void noTrackedFileMentionsStaging() throws Exception {
    Path root = repoRoot();
    List<String> hits = new ArrayList<>();
    for (String f : trackedFiles(root)) {
      if (f.toLowerCase(Locale.ROOT).contains("staging")) {
        hits.add(f + " (path)");
      }
      Path path = root.resolve(f);
      if (!Files.isRegularFile(path)) {
        continue; // tracked but deleted in the working tree
      }
      String[] lines = new String(Files.readAllBytes(path), StandardCharsets.ISO_8859_1).split("\n", -1);
      for (int i = 0; i < lines.length; i++) {
        if (lines[i].toLowerCase(Locale.ROOT).contains("staging")) {
          hits.add(f + ":" + (i + 1));
        }
      }
    }
    assertThat(hits).as("staging hits (file:line)").isEmpty();
  }
}
