#!/usr/bin/env bash
# verify-unit-tests-green.sh <owner/repo> <sha>
#
# Checks whether the push run of ci.yml on exactly <sha> has completed, successful "Unit tests" and
# "Lint" jobs. The release workflow's test job runs flipcash_tests, which covers both the unit tests
# and lintDebug, so it can skip those tasks only when both jobs passed on the same commit.
#
# Always exits 0. Prints the outcome, then a verified=true|false line, to stdout. When
# $GITHUB_OUTPUT is set it also appends verified=..., and on success job_url=... (the "Unit tests"
# job) and lint_job_url=... (the "Lint" job), to it. Every error, missing or ambiguous match,
# pending run, or job conclusion other than "success" gives verified=false, which means the caller
# runs the tests.

set -u

repo="${1:-}"
sha="${2:-}"

job_url=""
lint_job_url=""

finish() {
  # $1: true|false, $2: message
  local verified="$1" message="$2"
  printf '%s\n' "$message"
  printf 'verified=%s\n' "$verified"
  if [ -n "${GITHUB_OUTPUT:-}" ]; then
    printf 'verified=%s\n' "$verified" >> "$GITHUB_OUTPUT" 2>/dev/null \
      || echo "warning: could not write to GITHUB_OUTPUT" >&2
    if [ -n "$job_url" ]; then
      printf 'job_url=%s\n' "$job_url" >> "$GITHUB_OUTPUT" 2>/dev/null || true
    fi
    if [ -n "$lint_job_url" ]; then
      printf 'lint_job_url=%s\n' "$lint_job_url" >> "$GITHUB_OUTPUT" 2>/dev/null || true
    fi
  fi
  exit 0
}

command -v gh >/dev/null 2>&1 || finish false "gh is not installed"
[[ "$repo" =~ ^[A-Za-z0-9._-]+/[A-Za-z0-9._-]+$ ]] || finish false "invalid repo argument: '$repo'"
[[ "$sha" =~ ^[0-9a-f]{40}$ ]] || finish false "invalid sha argument: '$sha'"

# Push runs of ci.yml for this SHA. The jq filter embeds $sha, which the check above limits to hex.
runs_jq='"total \(.total_count)", (.workflow_runs[] | select(.head_sha == "'"$sha"'" and .event == "push") | "run \(.id) \(.status)")'
if ! runs_out=$(gh api "repos/$repo/actions/workflows/ci.yml/runs?head_sha=$sha&event=push&per_page=100" \
  --jq "$runs_jq" 2>&1); then
  finish false "could not list ci.yml runs: $(printf '%s' "$runs_out" | head -c 300)"
fi

total=$(printf '%s\n' "$runs_out" | sed -n 's/^total //p')
[[ "$total" =~ ^[0-9]+$ ]] || finish false "unexpected runs response"
[ "$total" -le 100 ] || finish false "ambiguous: $total ci.yml runs matched"

run_lines=$(printf '%s\n' "$runs_out" | grep '^run ' || true)
run_count=$(printf '%s' "$run_lines" | grep -c '^run ' || true)
[ "$run_count" -ge 1 ] || finish false "no ci.yml push run on $sha"
[ "$run_count" -eq 1 ] || finish false "ambiguous: $run_count ci.yml push runs on $sha"

read -r _ run_id run_status <<< "$run_lines"
[[ "$run_id" =~ ^[0-9]+$ ]] || finish false "unexpected run id '$run_id'"
[ "$run_status" = "completed" ] || finish false "ci.yml run $run_id is $run_status, not completed"

# Sets found_url to the job's URL, or calls finish false. Matches the job name exactly, in the
# latest attempt of the run (filter=latest is the default; stated so a rerun cannot change it).
found_url=""
check_job() {
  local name="$1" jobs_jq jobs_out jobs_total job_lines job_count job_status job_conclusion
  jobs_jq='"total \(.total_count)", (.jobs[] | select(.name == "'"$name"'") | "job \(.status) \(.conclusion // "none") \(.html_url)")'
  if ! jobs_out=$(gh api "repos/$repo/actions/runs/$run_id/jobs?filter=latest&per_page=100" \
    --jq "$jobs_jq" 2>&1); then
    finish false "could not list jobs of run $run_id: $(printf '%s' "$jobs_out" | head -c 300)"
  fi

  jobs_total=$(printf '%s\n' "$jobs_out" | sed -n 's/^total //p')
  [[ "$jobs_total" =~ ^[0-9]+$ ]] || finish false "unexpected jobs response for \"$name\""
  [ "$jobs_total" -le 100 ] || finish false "run $run_id has more than 100 jobs"

  job_lines=$(printf '%s\n' "$jobs_out" | grep '^job ' || true)
  job_count=$(printf '%s' "$job_lines" | grep -c '^job ' || true)
  [ "$job_count" -ge 1 ] || finish false "run $run_id has no \"$name\" job"
  [ "$job_count" -eq 1 ] || finish false "ambiguous: $job_count \"$name\" jobs in run $run_id"

  read -r _ job_status job_conclusion found_url <<< "$job_lines"
  [ "$job_status" = "completed" ] || finish false "\"$name\" in run $run_id is $job_status"
  [ "$job_conclusion" = "success" ] || finish false "\"$name\" in run $run_id concluded '$job_conclusion', not success"
}

check_job "Unit tests"
job_url="$found_url"
check_job "Lint"
lint_job_url="$found_url"

finish true "verified: \"Unit tests\" and \"Lint\" succeeded on $sha in ci.yml run $run_id: $job_url $lint_job_url"
