#!/usr/bin/env bash
# Usage: check-release-artifacts.sh <dir> <artifactId> <version> <pom-file>
# Fails unless the jar, sources jar, javadoc jar and pom exist and are non-empty. Run before signing or publishing.
set -euo pipefail

if [ "$#" -ne 4 ]; then
  echo "usage: $0 <dir> <artifactId> <version> <pom-file>" >&2
  exit 2
fi

dir="$1"
artifact="$2"
version="$3"
pom="$4"

case "$version" in
  *-SNAPSHOT) echo "::error::Refusing SNAPSHOT version $version" >&2; exit 1 ;;
esac

status=0
for f in "$dir/$artifact-$version.jar" "$dir/$artifact-$version-sources.jar" \
         "$dir/$artifact-$version-javadoc.jar" "$pom"; do
  if [ ! -f "$f" ]; then
    echo "::error::Missing release artifact: $f" >&2
    status=1
  elif [ ! -s "$f" ]; then
    echo "::error::Empty release artifact: $f" >&2
    status=1
  fi
done
exit "$status"
