#!/usr/bin/env python3
"""Fails when a unit-test task runs in no CI shard or in more than one.

The pull_request "Unit tests" job runs flipcashTestShard1..N instead of one
`generateEmojiList kotlinStorePackageLock jsNodeTest flipcashTestDebug` invocation. This script
asks Gradle (--dry-run, so nothing executes) which tasks each invocation would run, then checks
that every test-like task of the full invocation appears in exactly one shard and that the shards
add none of their own. The test-like filter (WORK below) is an allowlist, so a new kind of check
task could slip past it. To close that, the script also fails when any task of the full run, other
than the `:flipcashTestDebug` aggregator itself, runs in no shard at all.

  check-unit-test-shards.py [--shards N] [--dry-run-dir DIR]

--shards N     expected shard count (the matrix width in ci.yml); the shard file may not use others.
--dry-run-dir  read `<name>.txt` Gradle outputs from DIR instead of running Gradle (names: all, 1..N).
"""
import argparse
import re
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
SHARDS_FILE = ROOT / ".github/ci/unit-test-shards.txt"
ARGS = ROOT / "scripts/ci/unit-test-shard-args.sh"

# Tasks that do the testing. Everything else a dry run lists (compile, processResources, ...) may
# repeat across shards, because each shard builds what it needs.
WORK = re.compile(
    r"^:(?:.+:)?(?:testDebugUnitTest|testAndroidHostTest|test|jsNodeTest|checkColourLiterals"
    r"|checkAnalyticsEventsPage|checkDebugCurveAssets|kotlin\w*StorePackageLock)$"
)
TASK_LINE = re.compile(r"^(:\S+) SKIPPED$")
EXTRA_OF = {
    "checkColourLiterals": "extra:colour-literals",
    "checkAnalyticsEventsPage": "extra:analytics-events-page",
    "checkDebugCurveAssets": "extra:curve-assets",
}


def dry_run(name, dry_dir):
    if dry_dir:
        text = (Path(dry_dir) / f"{name}.txt").read_text()
    else:
        tasks = subprocess.check_output([str(ARGS), name], text=True).split()
        proc = subprocess.run(
            [str(ROOT / "gradlew"), "--dry-run", "-PskipCoverage=true", *tasks],
            cwd=ROOT, text=True, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
        )
        text = proc.stdout
        if proc.returncode != 0:
            sys.stderr.write(text[-4000:])
            sys.exit(f"Gradle --dry-run failed for '{name}'")
    every = {m.group(1) for line in text.splitlines() if (m := TASK_LINE.match(line))}
    return {t for t in every if WORK.match(t)}, every


def entry_for(task):
    """The line to put in the shard file for a task."""
    head, _, leaf = task.rpartition(":")
    if leaf in EXTRA_OF:
        return EXTRA_OF[leaf]
    if task == ":build-logic:convention:test":
        return "extra:build-logic-tests"
    if leaf in ("jsNodeTest",) or leaf.endswith("StorePackageLock"):
        return "extra:js-node-tests"
    return head


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--shards", type=int, default=3)
    ap.add_argument("--dry-run-dir")
    opts = ap.parse_args()
    problems = []

    assigned = {}  # entry -> [shard numbers]
    for raw in SHARDS_FILE.read_text().splitlines():
        parts = raw.split("#")[0].split()
        if not parts:
            continue
        if len(parts) != 2 or not parts[0].isdigit():
            problems.append(f"{SHARDS_FILE.name}: cannot parse line '{raw}'")
            continue
        n = int(parts[0])
        if not 1 <= n <= opts.shards:
            problems.append(f"{SHARDS_FILE.name}: shard {n} is outside 1..{opts.shards} ('{raw.strip()}')")
        assigned.setdefault(parts[1], []).append(n)
    for entry, shards in assigned.items():
        if len(shards) > 1:
            problems.append(f"'{entry}' is listed {len(shards)} times (shards {sorted(shards)}); keep one line")

    full, full_every = dry_run("all", opts.dry_run_dir)
    runs = {n: dry_run(str(n), opts.dry_run_dir) for n in range(1, opts.shards + 1)}
    per_shard = {n: work for n, (work, _) in runs.items()}
    shard_every = set().union(*(every for _, every in runs.values()))

    owners = {}
    for n, tasks in per_shard.items():
        for t in tasks:
            owners.setdefault(t, []).append(n)
        if not tasks:
            problems.append(f"shard {n} runs no test task")

    for t in sorted(full):
        got = owners.get(t, [])
        if not got:
            problems.append(f"{t} runs in no shard. Add '<shard> {entry_for(t)}' to {SHARDS_FILE.relative_to(ROOT)}")
        elif len(got) > 1:
            problems.append(f"{t} runs in shards {got}. Each task must be in exactly one shard")
    for t in sorted(set(owners) - full):
        problems.append(f"{t} runs in shard {owners[t]} but not in the full run")

    # Not caught above when WORK does not match the task's name.
    uncovered = sorted(full_every - shard_every - {":flipcashTestDebug"} - full)
    if len(full_every) < 20:
        problems.append(f"the full dry run lists only {len(full_every)} tasks; Gradle output was not parsed")
    for t in uncovered:
        problems.append(f"{t} is in the full run but in no shard (not recognised as a test task by WORK; "
                        "add it to a shard's entry or extend WORK)")

    known = {entry_for(t) for t in full}
    for entry in sorted(set(assigned) - known):
        problems.append(f"stale line '{assigned[entry][0]} {entry}': no such test task in the full run. Remove it")

    print(f"full run: {len(full)} test-like tasks; "
          + ", ".join(f"shard {n}: {len(t)}" for n, t in per_shard.items()))
    if problems:
        print("\nUnit-test shard check failed:")
        for p in problems:
            print(f"  - {p}")
        return 1
    print("OK: every test-like task of the full run is in exactly one shard, and the shards add none.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
