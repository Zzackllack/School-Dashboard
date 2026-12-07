#!/usr/bin/env bash
set -euo pipefail

log_file=$(mktemp)
trap 'rm -f -- "$log_file"' EXIT

if mvn --batch-mode -Dstyle.color=never "$@" 2>&1 | tee "$log_file"; then
  exit 0
else
  maven_status=$?
fi

# A Maven warning can precede an unrelated build failure. Retry only when a
# Maven Central 429 appears in the actual error, using an independent mirror.
if ! grep -Eq '^\[(ERROR|FATAL)\].*https://(repo\.maven\.apache\.org|repo1\.maven\.org)/maven2.*(HTTP Status:|status) 429([^0-9]|$)' "$log_file"; then
  exit "$maven_status"
fi

repository_root=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)
echo 'Maven Central rate-limited the build. Retrying once through the Google Cloud mirror.'
mvn --batch-mode -Dstyle.color=never --strict-checksums --settings "$repository_root/.github/maven-central-mirror.xml" "$@"
