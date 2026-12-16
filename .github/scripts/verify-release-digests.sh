#!/usr/bin/env bash
# Verifies the release artifacts right before deploy.
# Inputs (environment): VERSION, JAR_SHA256, SOURCES_SHA256, JAVADOC_SHA256, POM_SHA256.
# Run from the repository root: release-artifacts/ holds the downloaded set, target/ the rebuilt one.
set -euo pipefail

downloaded="${RELEASE_ARTIFACTS_DIR:-release-artifacts}"
rebuilt="${BUILT_ARTIFACTS_DIR:-target}"

count="$(find "$downloaded" -mindepth 1 -maxdepth 1 -type f | wc -l)"
total="$(find "$downloaded" -mindepth 1 | wc -l)"
if [ "$count" -ne 4 ] || [ "$total" -ne 4 ]; then
  echo "::error::$downloaded holds $count regular files out of $total entries, expected exactly 4 files"
  exit 1
fi

check() {
  local f="emailawesome-java-${VERSION}$1" expected="$2" dir actual
  if [ -z "$expected" ]; then
    echo "::error::Empty build job digest for $f"
    exit 1
  fi
  for dir in "$downloaded" "$rebuilt"; do
    if [ ! -f "$dir/$f" ]; then
      echo "::error::Missing $dir/$f"
      exit 1
    fi
    actual="$(sha256sum "$dir/$f" | cut -d' ' -f1)"
    if [ "$actual" != "$expected" ]; then
      echo "::error::$dir/$f SHA-256 $actual does not match the build job digest '$expected'"
      exit 1
    fi
  done
}

check .jar "${JAR_SHA256:-}"
check -sources.jar "${SOURCES_SHA256:-}"
check -javadoc.jar "${JAVADOC_SHA256:-}"
check .pom "${POM_SHA256:-}"
