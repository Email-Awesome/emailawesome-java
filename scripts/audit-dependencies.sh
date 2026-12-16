#!/usr/bin/env bash
# Usage: audit-dependencies.sh <dependency-list-file>
# The file is the output of `mvnw dependency:list -DincludeScope=runtime`. Queries the OSV database
# (https://osv.dev) for every runtime dependency and fails on any known vulnerability or on any
# lookup failure (fail closed). Needs curl and jq; holds no secrets.
set -euo pipefail

if [ "$#" -ne 1 ]; then
  echo "usage: $0 <dependency-list-file>" >&2
  exit 2
fi

status=0
count=0
while IFS= read -r line || [ -n "$line" ]; do
  # Coordinates are indented: "   group:artifact:type[:classifier]:version:scope -- module ...".
  # Anything not indented is a heading or blank; an indented line that is not a coordinate fails closed.
  case "$line" in
    [[:space:]]*) ;;
    *) continue ;;
  esac
  coords="$(printf '%s' "$line" | sed -E 's/^[[:space:]]+//; s/[[:space:]]+--.*$//; s/[[:space:]]+$//')"
  [ -n "$coords" ] || continue
  IFS=: read -r -a parts <<<"$coords"
  case "${#parts[@]}" in
    5) group="${parts[0]}"; artifact="${parts[1]}"; version="${parts[3]}" ;;
    6) group="${parts[0]}"; artifact="${parts[1]}"; version="${parts[4]}" ;; # with a classifier
    *) echo "::error::Cannot parse dependency line: $coords" >&2; exit 1 ;;
  esac
  if [ -z "$group" ] || [ -z "$artifact" ] || [ -z "$version" ]; then
    echo "::error::Cannot parse dependency line: $coords" >&2
    exit 1
  fi
  body="$(jq -n --arg n "$group:$artifact" --arg v "$version" \
    '{package: {name: $n, ecosystem: "Maven"}, version: $v}')"
  resp="$(curl -fsS --retry 3 --max-time 30 -H 'Content-Type: application/json' \
    -d "$body" https://api.osv.dev/v1/query)" || { echo "::error::OSV lookup failed for $group:$artifact:$version" >&2; exit 1; }
  if ! printf '%s' "$resp" | jq -e 'type == "object"' >/dev/null 2>&1; then
    echo "::error::OSV returned an unreadable response for $group:$artifact:$version" >&2
    exit 1
  fi
  count=$((count + 1))
  ids="$(printf '%s' "$resp" | jq -r '[.vulns[]?.id] | join(", ")')" \
    || { echo "::error::Cannot read the OSV response for $group:$artifact:$version" >&2; exit 1; }
  if [ -n "$ids" ]; then
    echo "::error::$group:$artifact:$version has known vulnerabilities: $ids" >&2
    status=1
  fi
done <"$1"

if [ "$count" -eq 0 ]; then
  echo "::error::No dependencies found in $1; refusing to report a clean audit" >&2
  exit 1
fi
echo "Audited $count runtime dependencies against OSV"
exit "$status"
