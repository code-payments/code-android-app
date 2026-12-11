#!/usr/bin/env bash
# release-cache-prepare.sh
#
# Layers the restored ~/.gradle/release-build-cache delta onto ~/.gradle/caches/build-cache-1
# (already populated by setup-gradle from ci.yml's unit-tests cache) while recording a baseline
# snapshot and start timestamp so release-cache-collect.sh can save back only the release entries
# read or written during this build.
#
# Also refreshes timestamps on restored CMake native outputs when CMAKE_CACHE_HIT=true so Ninja
# sees them as newer than the freshly checked-out C++ sources.

set -euo pipefail

cache_dir="$HOME/.gradle/caches/build-cache-1"
release_cache_dir="$HOME/.gradle/release-build-cache"
mkdir -p "$cache_dir" "$release_cache_dir"

LC_ALL=C ls -1 "$cache_dir" | LC_ALL=C sort > /tmp/unit-tests-cache-entries.txt

while IFS= read -r f; do
  base=$(basename "$f")
  if [ ! -e "$cache_dir/$base" ]; then
    ln "$f" "$cache_dir/$base" 2>/dev/null || cp -p "$f" "$cache_dir/$base"
  fi
done < <(find "$release_cache_dir" -maxdepth 1 -type f)

sleep 1
touch /tmp/release-build-start

if [ "${CMAKE_CACHE_HIT:-}" = "true" ]; then
  find libs/encryption/ed25519-native/.cxx vendor/kik/scanner/.cxx \
    -type f -exec touch {} + 2>/dev/null || true
  sleep 1
  find libs/encryption/ed25519-native/build/intermediates/cxx vendor/kik/scanner/build/intermediates/cxx \
    -type f -exec touch {} + 2>/dev/null || true
fi
