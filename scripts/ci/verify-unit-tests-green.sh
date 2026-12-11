#!/usr/bin/env bash
# verify-unit-tests-green.sh <owner/repo> <sha>
#
# Checks whether the push run of ci.yml on exactly <sha> has completed, successful "Unit tests" and
# "Lint" jobs. When the push run is still queued or in progress (e.g. a release dispatched right
# after pushing to code/cash), waits for those two jobs to finish rather than launching a duplicate
# test+lint run on the release runner.
#
# Always exits 0. Prints the outcome, then a verified=true|false line, to stdout. When
# $GITHUB_OUTPUT is set it also appends verified=..., and on success job_url=... (the "Unit tests"
# job) and lint_job_url=... (the "Lint" job), to it. Every error, missing or ambiguous match,
# timeout, or job conclusion other than "success" gives verified=false, which means the caller
# runs the tests.

set -u

repo="${1:-}"
sha="${2:-}"

poll_interval="${POLL_INTERVAL_SECONDS:-15}"
max_wait="${MAX_WAIT_SECONDS:-1800}"
discovery_wait="${DISCOVERY_WAIT_SECONDS:-15}"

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
[[ "$poll_interval" =~ ^[0-9]+$ ]] && [ "$poll_interval" -ge 1 ] || poll_interval=15
[[ "$max_wait" =~ ^[0-9]+$ ]] || max_wait=1800
[[ "$discovery_wait" =~ ^[0-9]+$ ]] || discovery_wait=15

# Look up push runs of ci.yml for this SHA. If none is found on the first attempt and
# discovery_wait > 0, wait once and recheck to cover GitHub Actions webhook registration lag
# when a release is dispatched seconds after a push.
runs_jq='"total \(.total_count)", (.workflow_runs[] | select(.head_sha == "'"$sha"'" and .event == "push") | "run \(.id) \(.status)")'

fetch_push_run() {
  local runs_out total run_lines run_count
  if ! runs_out=$(gh api "repos/$repo/actions/workflows/ci.yml/runs?head_sha=$sha&event=push&per_page=100" \
    --jq "$runs_jq" 2>&1); then
    finish false "could not list ci.yml runs: $(printf '%s' "$runs_out" | head -c 300)"
  fi

  total=$(printf '%s\n' "$runs_out" | sed -n 's/^total //p')
  [[ "$total" =~ ^[0-9]+$ ]] || finish false "unexpected runs response"
  [ "$total" -le 100 ] || finish false "ambiguous: $total ci.yml runs matched"

  run_lines=$(printf '%s\n' "$runs_out" | grep '^run ' || true)
  run_count=$(printf '%s' "$run_lines" | grep -c '^run ' || true)
  if [ "$run_count" -eq 0 ]; then
    run_id=""
    run_status=""
    return 0
  fi
  [ "$run_count" -eq 1 ] || finish false "ambiguous: $run_count ci.yml push runs on $sha"

  read -r _ run_id run_status <<< "$run_lines"
  [[ "$run_id" =~ ^[0-9]+$ ]] || finish false "unexpected run id '$run_id'"
}

run_id=""
run_status=""
fetch_push_run
if [ -z "$run_id" ] && [ "$discovery_wait" -gt 0 ]; then
  printf 'no ci.yml push run on %s yet; rechecking in %ss\n' "$sha" "$discovery_wait"
  sleep "$discovery_wait"
  fetch_push_run
fi
[ -n "$run_id" ] || finish false "no ci.yml push run on $sha"

# Inspect a single job in the latest attempt of $run_id from already-fetched jobs output.
# Sets found_state to: pass | fail | pending | missing | ambiguous
# and found_url / found_detail for logging.
inspect_job() {
  local name="$1" jobs_out="$2" job_lines job_count job_status job_conclusion
  found_state=""
  found_url=""
  found_detail=""

  job_lines=$(printf '%s\n' "$jobs_out" | awk -F '\t' -v target="$name" '$1 == "job" && $2 == target { print $3 "\t" $4 "\t" $5 }')
  if [ -z "$job_lines" ]; then
    found_state="missing"
    found_detail="not created yet"
    return 0
  fi

  job_count=$(printf '%s\n' "$job_lines" | wc -l | tr -d ' ')
  if [ "$job_count" -ne 1 ]; then
    found_state="ambiguous"
    found_detail="ambiguous: $job_count \"$name\" jobs in run $run_id"
    return 0
  fi

  IFS=$'\t' read -r job_status job_conclusion found_url <<< "$job_lines"
  if [ "$job_status" = "completed" ]; then
    if [ "$job_conclusion" = "success" ]; then
      found_state="pass"
      found_detail="completed/success"
    else
      found_state="fail"
      found_detail="\"$name\" in run $run_id concluded '$job_conclusion', not success"
    fi
  else
    found_state="pending"
    found_detail="$job_status"
  fi
}

jobs_jq='"total\t\(.total_count)", (.jobs[] | "job\t\(.name)\t\(.status)\t\(.conclusion // "none")\t\(.html_url)")'
start_epoch=$(date +%s)
api_errors=0

while true; do
  if ! jobs_out=$(gh api "repos/$repo/actions/runs/$run_id/jobs?filter=latest&per_page=100" \
    --jq "$jobs_jq" 2>&1); then
    api_errors=$((api_errors + 1))
    if [ "$api_errors" -ge 3 ]; then
      finish false "could not list jobs of run $run_id after $api_errors attempts: $(printf '%s' "$jobs_out" | head -c 300)"
    fi
    printf 'transient error listing jobs of run %s (attempt %d/3); retrying in %ss\n' "$run_id" "$api_errors" "$poll_interval"
    sleep "$poll_interval"
    continue
  fi
  api_errors=0

  jobs_total=$(printf '%s\n' "$jobs_out" | awk -F '\t' '$1 == "total" { print $2; exit }')
  [[ "$jobs_total" =~ ^[0-9]+$ ]] || finish false "unexpected jobs response for run $run_id"
  [ "$jobs_total" -le 100 ] || finish false "run $run_id has more than 100 jobs"

  inspect_job "Unit tests" "$jobs_out"
  unit_state="$found_state"
  unit_url="$found_url"
  unit_detail="$found_detail"

  inspect_job "Lint" "$jobs_out"
  lint_state="$found_state"
  lint_url="$found_url"
  lint_detail="$found_detail"

  if [ "$unit_state" = "ambiguous" ]; then finish false "$unit_detail"; fi
  if [ "$lint_state" = "ambiguous" ]; then finish false "$lint_detail"; fi
  if [ "$unit_state" = "fail" ]; then finish false "$unit_detail"; fi
  if [ "$lint_state" = "fail" ]; then finish false "$lint_detail"; fi

  if [ "$unit_state" = "pass" ] && [ "$lint_state" = "pass" ]; then
    job_url="$unit_url"
    lint_job_url="$lint_url"
    finish true "verified: \"Unit tests\" and \"Lint\" succeeded on $sha in ci.yml run $run_id: $job_url $lint_job_url"
  fi

  # Refresh run status if either job is missing so we don't wait forever on a completed run
  # that never created one of the required jobs.
  if [ "$unit_state" = "missing" ] || [ "$lint_state" = "missing" ]; then
    current_status=$(gh api "repos/$repo/actions/runs/$run_id" --jq '.status' 2>/dev/null || echo "$run_status")
    if [ "$current_status" = "completed" ]; then
      if [ "$unit_state" = "missing" ]; then
        finish false "run $run_id completed with no \"Unit tests\" job"
      else
        finish false "run $run_id completed with no \"Lint\" job"
      fi
    fi
  fi

  elapsed=$(( $(date +%s) - start_epoch ))
  if [ "$elapsed" -ge "$max_wait" ]; then
    finish false "timed out after ${elapsed}s waiting for ci.yml run $run_id (Unit tests: $unit_detail, Lint: $lint_detail)"
  fi

  printf 'waiting for ci.yml run %s (Unit tests: %s, Lint: %s) [%ds/%ds]\n' \
    "$run_id" "$unit_detail" "$lint_detail" "$elapsed" "$max_wait"
  sleep "$poll_interval"
done
