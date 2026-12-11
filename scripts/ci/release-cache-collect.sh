#!/usr/bin/env bash
# release-cache-collect.sh
#
# Rebuilds ~/.gradle/release-build-cache with the 32-hex Gradle build-cache entries not already
# present in ci.yml's unit-tests cache (pruning anything older than 14 days). Note: Gradle's
# FileAccessTimeJournal tracks cache hits in journal-1/ rather than bumping file mtime on every
# hit on Linux, so we must not filter strictly by -newer /tmp/release-build-start.

set -euo pipefail

cache_dir="$HOME/.gradle/caches/build-cache-1"
release_cache_dir="$HOME/.gradle/release-build-cache"

rm -rf "$release_cache_dir"
mkdir -p "$release_cache_dir"

LC_ALL=C comm -23 \
  <(find "$cache_dir" -maxdepth 1 -type f -mtime -14 \
    | sed 's|.*/||' \
    | { grep -E '^[0-9a-f]{32}$' || true; } \
    | LC_ALL=C sort) \
  /tmp/unit-tests-cache-entries.txt \
  | while IFS= read -r base; do
      ln "$cache_dir/$base" "$release_cache_dir/$base" 2>/dev/null \
        || cp -p "$cache_dir/$base" "$release_cache_dir/$base"
    done

count=$(ls -1 "$release_cache_dir" | wc -l | tr -d ' ')
size=$(du -sh "$release_cache_dir" | cut -f1)
echo "Collected $count release build-cache entries ($size)"
