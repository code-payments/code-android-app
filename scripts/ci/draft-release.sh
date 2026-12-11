#!/usr/bin/env bash
# scripts/ci/draft-release.sh
#
# Tags the commit that built a production versionCode and opens a draft GitHub
# release for it. Publishing the draft stays a human step.
#
# Usage: bash scripts/ci/draft-release.sh <versionCode> <versionName>
#
# versionCode is `git rev-list --count HEAD` at build time (see
# apps/flipcash/app/build.gradle.kts), so the Nth commit on code/cash is the
# commit that built it. That holds only when the build came from code/cash: a
# build dispatched from a branch has the branch's count, which maps to a
# different code/cash commit. Counting back cannot tell the two apart on linear
# history, so before tagging the script requires a run of the upload workflow on
# the mapped commit whose `deploy` job succeeded (a deploy=false run proves
# nothing), and fails (until a person drafts the release by hand) when there is
# none. It also fails when the tag already exists at another commit.
#
# Idempotent: a release (draft or published) that already exists for the tag is
# left alone, apart from a warning when its tag is not at the mapped commit.
# A missing tag is created at the mapped commit, so a run that failed halfway is
# finished by dispatching bump-patch again.
#
# Env:
#   GH_TOKEN           — token with contents:write (BOT_GITHUB_TOKEN in CI)
#   REPO               — owner/name (default: code-payments/code-android-app)
#   BASE_REF           — branch to map versionCode on (default: origin/code/cash, else HEAD)
#   ANTHROPIC_FEDERATION_RULE_ID, ANTHROPIC_ORGANIZATION_ID,
#   ANTHROPIC_SERVICE_ACCOUNT_ID, ANTHROPIC_WORKSPACE_ID
#                      — optional. When all are set and the job has
#                        `id-token: write`, the script exchanges the job's GitHub
#                        OIDC token for an Anthropic access token (workload
#                        identity federation, no stored key) and Haiku rewrites
#                        the changelog into user-facing notes. Otherwise, or on
#                        any failure, the draft carries the grouped changelog
#                        with commit hashes stripped.
#   DRY_RUN=true       — print what would happen, change nothing. The Anthropic
#                        call still runs when federation is available, so a dry
#                        run in CI shows the real notes.
#   PREV_TAG           — changelog base, in place of the tag just before this one.

set -euo pipefail

# `${1-}`, not `${1:?}`: the workflow passes empty values when Play has no named
# production release, and that should reach the warning below, not a usage error.
CODE="${1-}"
NAME="${2-}"
REPO="${REPO:-code-payments/code-android-app}"
DRY_RUN="${DRY_RUN:-false}"
TAG="fcash/$NAME"

if ! [[ "$CODE" =~ ^[0-9]+$ ]] || ! [[ "$NAME" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]]; then
  echo "::warning::No release draft: production is versionCode='$CODE' versionName='$NAME', which is not a usable pair. Draft it by hand."
  exit 0
fi

BASE_REF="${BASE_REF:-}"
if [ -z "$BASE_REF" ]; then
  if git rev-parse --verify -q origin/code/cash >/dev/null; then BASE_REF=origin/code/cash; else BASE_REF=HEAD; fi
fi

run() { if [ "$DRY_RUN" = "true" ]; then echo "[dry-run] $*"; else "$@"; fi; }

# --- commit that built this versionCode --------------------------------------
SHA=$(git rev-list --reverse "$BASE_REF" | sed -n "${CODE}p")
if [ -z "$SHA" ]; then
  echo "::error::No commit #$CODE on $BASE_REF"; exit 1
fi
COUNT=$(git rev-list --count "$SHA")
if [ "$COUNT" != "$CODE" ]; then
  echo "::error::Commit $SHA has count $COUNT, not versionCode $CODE (history is not linear)"; exit 1
fi
echo "versionCode $CODE -> $SHA ($(git log -1 --format=%s "$SHA"))"

# --- already released? -------------------------------------------------------
# Read the list into a variable first: `grep -q` exits on its first match, which
# fails a `gh | grep -q` pipeline under pipefail.
RELEASED=$(gh release list --repo "$REPO" --limit 100 --json tagName --jq '.[].tagName')
if grep -qx "$TAG" <<<"$RELEASED"; then
  if git rev-parse --verify -q "refs/tags/$TAG" >/dev/null && [ "$(git rev-list -n1 "$TAG")" != "$SHA" ]; then
    echo "::warning::Release $TAG exists, but its tag is at $(git rev-list -n1 "$TAG") and versionCode $CODE was built from $SHA. Retag if the release is still a draft."
  else
    echo "Release $TAG already exists, nothing to do"
  fi
  exit 0
fi

# --- was this commit actually built and uploaded? ----------------------------
BUILT=0
for RUN in $(gh run list --repo "$REPO" --workflow build-fcash2-upload-android.yml --commit "$SHA" --status success --json databaseId --jq '.[].databaseId'); do
  DEPLOYED=$(gh api "repos/$REPO/actions/runs/$RUN/jobs" --jq '[.jobs[] | select(.name == "deploy" and .conclusion == "success")] | length')
  if [ "${DEPLOYED:-0}" -gt 0 ]; then BUILT=1; break; fi
done
if [ "$BUILT" = "0" ]; then
  echo "::error::No upload run with a successful deploy job for $SHA, so versionCode $CODE was probably built from another branch. Not tagging; create $TAG by hand."
  exit 1
fi

# --- tag ---------------------------------------------------------------------
if git rev-parse --verify -q "refs/tags/$TAG" >/dev/null; then
  TAG_SHA=$(git rev-list -n1 "$TAG")
  if [ "$TAG_SHA" != "$SHA" ]; then
    echo "::error::Tag $TAG exists at $TAG_SHA but versionCode $CODE was built from $SHA. Not drafting against the wrong commit; fix the tag by hand."
    exit 1
  fi
else
  run git tag "$TAG" "$SHA"
  run git push origin "refs/tags/$TAG"
fi

# --- previous release tag ----------------------------------------------------
PREV="${PREV_TAG:-}"
[ -n "$PREV" ] || PREV=$( { git tag -l 'fcash/[0-9]*'; echo "$TAG"; } | sort -uV | grep -B1 -Fx "$TAG" | head -1)
if [ "$PREV" = "$TAG" ] || [ -z "$PREV" ]; then
  echo "::warning::No earlier fcash tag found; drafting without a changelog"
  RAW=""
  COMPARE=""
else
  # shellcheck disable=SC2016 # the backticks are literal, matching changelog.sh's output
  RAW=$(bash scripts/changelog.sh "$PREV" "$SHA" | sed -E '/^## /d; s/ \(`[0-9a-f]+`\)$//')
  case "$RAW" in "No commits between"*) RAW="" ;; esac
  COMPARE="**Full Changelog**: https://github.com/$REPO/compare/$PREV...$TAG"
fi

# --- notes -------------------------------------------------------------------
# Workload identity federation: exchange the job's GitHub OIDC token for a
# short-lived Anthropic access token. Prints the token, or fails.
anthropic_access_token() {
  [ -n "${ANTHROPIC_FEDERATION_RULE_ID:-}" ] && [ -n "${ACTIONS_ID_TOKEN_REQUEST_URL:-}" ] || return 1
  local jwt
  jwt=$(curl -sS --fail --max-time 30 -H "Authorization: bearer $ACTIONS_ID_TOKEN_REQUEST_TOKEN" \
    "${ACTIONS_ID_TOKEN_REQUEST_URL}&audience=https://api.anthropic.com" | jq -er '.value') || return 1
  echo "::add-mask::$jwt" >&2
  jq -n --arg jwt "$jwt" \
    --arg rule "$ANTHROPIC_FEDERATION_RULE_ID" \
    --arg org "${ANTHROPIC_ORGANIZATION_ID:-}" \
    --arg sa "${ANTHROPIC_SERVICE_ACCOUNT_ID:-}" \
    --arg ws "${ANTHROPIC_WORKSPACE_ID:-}" \
    '{grant_type: "urn:ietf:params:oauth:grant-type:jwt-bearer", assertion: $jwt, federation_rule_id: $rule, organization_id: $org, service_account_id: $sa, workspace_id: $ws}' \
    | curl -sS --fail --max-time 30 https://api.anthropic.com/v1/oauth/token \
        -H "content-type: application/json" --data @- | jq -er '.access_token'
}

NOTES="$RAW"
if [ -n "$RAW" ] && ACCESS_TOKEN=$(anthropic_access_token); then
  echo "::add-mask::$ACCESS_TOKEN"
  PROMPT="$(cat scripts/ci/release-notes-prompt.md)

Commits:

$RAW"
  RESPONSE=$(curl -sS --max-time 60 https://api.anthropic.com/v1/messages \
    -H "authorization: Bearer $ACCESS_TOKEN" \
    -H "anthropic-version: 2026-10-21" \
    -H "content-type: application/json" \
    -d "$(jq -n --arg p "$PROMPT" '{model: "claude-haiku-5-5", max_tokens: 4000, messages: [{role: "user", content: $p}]}')" || true)
  REWRITE=$(printf '%s' "$RESPONSE" | jq -r '[.content[]? | select(.type == "text") | .text] | join("")' 2>/dev/null || true)
  if [ -n "$REWRITE" ]; then
    NOTES="$REWRITE"
  else
    echo "::warning::Haiku rewrite failed ($(printf '%s' "$RESPONSE" | jq -r '.error.message // empty' 2>/dev/null | cut -c1-300); response: $(printf '%s' "$RESPONSE" | tr '\n' ' ' | cut -c1-300)); the draft carries the raw changelog"
  fi
elif [ -n "$RAW" ]; then
  echo "No Anthropic token (federation not configured, or the exchange failed); the draft carries the raw changelog"
fi
[ -n "$NOTES" ] || NOTES="Bug fixes and performance improvements."
NOTES="$NOTES

$COMPARE"

# --- draft release -----------------------------------------------------------
if [ "$DRY_RUN" = "true" ]; then
  echo "[dry-run] gh release create $TAG --draft --verify-tag --title $NAME"
  printf '%s\n' "$NOTES"
else
  printf '%s\n' "$NOTES" | gh release create "$TAG" --repo "$REPO" --draft --verify-tag --title "$NAME" --notes-file -
fi
