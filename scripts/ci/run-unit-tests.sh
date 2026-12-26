#!/usr/bin/env bash
# Runs the CI unit-test tasks: `all` (one job) or shard N (one matrix leg). Task lists come from
# unit-test-shard-args.sh.
#
# Same tasks as the `flipcash_tests` fastlane lane minus lint, without the Ruby setup.
# kotlinStorePackageLock fails when kotlin-js-store/package-lock.json no longer matches the
# JS dependencies. jsNodeTest runs every module's common tests on Node (the Kotlin Gradle
# plugin downloads Node from nodejs.org on first use).
#
# Heap caps for this job. The runner has 16 GB. With gradle.properties' -Xmx6g, the Gradle
# daemon and each Kotlin daemon (which inherits it) may grow to 6 GB, beside up to four 2 GB
# test JVMs. On #1996 that filled RAM and swap: the runner was shut down twice and a third run
# swapped until a timing-sensitive test failed. These caps keep the peak inside the runner.
set -euo pipefail

here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
root="$(cd "$here/../.." && pwd)"

read -r -a tasks < <("$here/unit-test-shard-args.sh" "${1:?usage: run-unit-tests.sh all|<shard number>}")

# Give the sampler its own process group so cleanup also stops sleep.
set -m
while true; do
  ram=$(free -m | awk '/^Mem:/ {printf "RAM %d MiB used, %d MiB available", $3, $7} /^Swap:/ {printf ", swap %d MiB used", $3}')
  java=$(ps -eo comm=,rss= | awk '$1 == "java" {n++; rss += $2} END {printf "%d Java processes, %d MiB RSS", n, rss/1024}')
  echo "$ram, $java"
  sleep 30
done &
monitor=$!
set +m
trap 'kill -- "-$monitor" 2>/dev/null || true' EXIT

cd "$root"
echo "Running: ${tasks[*]}"
./gradlew \
  -Dorg.gradle.jvmargs="-Xmx4g -XX:+HeapDumpOnOutOfMemoryError -XX:+UseParallelGC -XX:MaxMetaspaceSize=1024m -Dkotlin.daemon.jvm.options=-XX:MaxMetaspaceSize=1g -Dlint.nullness.ignore-deprecated=true" \
  "-Pkotlin.daemon.jvmargs=-Xmx3g -XX:MaxMetaspaceSize=1g" \
  -PskipCoverage=true \
  "${tasks[@]}"
