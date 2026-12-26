#!/usr/bin/env bash
# Prints the Gradle tasks the CI "Unit tests" job runs.
#   unit-test-shard-args.sh all   what a single job runs (push to code/cash, manual runs)
#   unit-test-shard-args.sh N     shard N of the pull_request run, from .github/ci/unit-test-shards.txt
set -euo pipefail

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
shards_file="${SHARDS_FILE:-$root/.github/ci/unit-test-shards.txt}"
which="${1:?usage: unit-test-shard-args.sh all|<shard number>}"

if [[ "$which" == "all" ]]; then
  echo "generateEmojiList kotlinStorePackageLock jsNodeTest flipcashTestDebug"
  exit 0
fi

[[ -f "$shards_file" ]] || { echo "unit-test-shard-args.sh: shard file $shards_file not found" >&2; exit 1; }

# flipcashTestShardN only exists when the file assigns something to shard N.
tasks="generateEmojiList flipcashTestShard$which"
if awk -v s="$which" '{sub(/#.*/, "")} $1 == s && $2 == "extra:js-node-tests" {found = 1} END {exit !found}' "$shards_file"; then
  tasks="$tasks kotlinStorePackageLock jsNodeTest"
fi
echo "$tasks"
