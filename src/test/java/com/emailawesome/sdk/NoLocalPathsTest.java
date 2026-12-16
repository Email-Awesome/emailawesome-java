package com.emailawesome.sdk;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;

/** No git-tracked text file may contain a generic local home-directory path. */
class NoLocalPathsTest {

  private static final Path BASE = Path.of(System.getProperty("basedir", "")).toAbsolutePath();

  // Assembled from parts so that this file does not match itself.
  private static final List<String> FORBIDDEN =
      List.of(
          "/" + "home" + "/",
          "/" + "Users" + "/",
          "C:" + "\\" + "Users" + "\\",
          "C:" + "/" + "Users" + "/");

  private static List<String> trackedFiles() throws IOException, InterruptedException {
    final Process p;
    try {
      p = new ProcessBuilder("git", "ls-files", "-z").directory(BASE.toFile()).start();
    } catch (IOException e) {
      throw new AssertionError("git is required on the PATH of the test JVM: " + e.getMessage(), e);
    }
    final CompletableFuture<byte[]> err =
        CompletableFuture.supplyAsync(
            () -> {
              try {
                return p.getErrorStream().readAllBytes();
              } catch (IOException e) {
                return new byte[0];
              }
            });
    final byte[] out = p.getInputStream().readAllBytes();
    final int exit = p.waitFor();
    final String stderr = new String(err.join(), StandardCharsets.UTF_8);
    assertThat(exit).as("git ls-files exit code, stderr: " + stderr).isZero();
    final List<String> files = new ArrayList<>();
    for (final String f : new String(out, StandardCharsets.UTF_8).split("\0")) {
      if (!f.isEmpty()) {
        files.add(f);
      }
    }
    return files;
  }

  private static boolean isText(final byte[] bytes) {
    for (final byte b : bytes) {
      if (b == 0) {
        return false;
      }
    }
    return true;
  }

  @Test
  void noTrackedTextFileContainsAGenericHomePath() throws Exception {
    final List<String> hits = new ArrayList<>();
    int scanned = 0;
    for (final String f : trackedFiles()) {
      final Path path = BASE.resolve(f);
      if (!Files.isRegularFile(path)) {
        continue; // tracked but deleted in the working tree
      }
      final byte[] bytes = Files.readAllBytes(path);
      if (!isText(bytes)) {
        continue;
      }
      scanned++;
      final String[] lines = new String(bytes, StandardCharsets.ISO_8859_1).split("\n", -1);
      for (int i = 0; i < lines.length; i++) {
        for (final String needle : FORBIDDEN) {
          if (lines[i].contains(needle)) {
            hits.add(f + ":" + (i + 1));
            break;
          }
        }
      }
    }
    assertThat(scanned).as("text files scanned").isGreaterThan(20);
    assertThat(hits).as("local path hits (file:line)").isEmpty();
  }
}
