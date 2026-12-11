#!/usr/bin/env bash
# upload-play-store.sh
#
# Uploads a signed AAB and its ProGuard mapping file directly to Google Play Developer API v3,
# assigns the uploaded versionCode to PLAYSTORE_TRACK with RELEASE_STATUS, and commits the edit.
# Replaces Ruby/Fastlane supply in CI (~20s saved per deploy, no EOL Ruby 2.7 dependency).
#
# Required env:
#   SERVICE_ACCOUNT_KEY_JSON — path to Google Play service account JSON key
#   PACKAGE_NAME             — e.g. com.flipcash.app.android
#   PLAYSTORE_TRACK          — internal | alpha | beta | production
#   RELEASE_STATUS           — completed | draft | inProgress | halted
#   AAB_PATH                 — path to app-release.aab
#
# Optional env:
#   MAPPING_PATH             — path to R8/ProGuard mapping.txt (uploaded if present)
#   USER_FRACTION            — required by Play API when RELEASE_STATUS=inProgress (e.g. 0.1)

set -euo pipefail

: "${SERVICE_ACCOUNT_KEY_JSON:?SERVICE_ACCOUNT_KEY_JSON not set}"
: "${PACKAGE_NAME:?PACKAGE_NAME not set}"
: "${PLAYSTORE_TRACK:?PLAYSTORE_TRACK not set}"
: "${RELEASE_STATUS:?RELEASE_STATUS not set}"
: "${AAB_PATH:?AAB_PATH not set}"

[ -f "$SERVICE_ACCOUNT_KEY_JSON" ] || { echo "Service account JSON not found: $SERVICE_ACCOUNT_KEY_JSON" >&2; exit 1; }
[ -f "$AAB_PATH" ] || { echo "AAB not found: $AAB_PATH" >&2; exit 1; }

# --- Mint OAuth2 access token (same JWT bearer flow as scripts/update-release-manifest.sh) ---
NOW=$(date +%s)
EXP=$((NOW + 3600))
CLIENT_EMAIL=$(jq -r .client_email "$SERVICE_ACCOUNT_KEY_JSON")
PRIVATE_KEY=$(jq -r .private_key "$SERVICE_ACCOUNT_KEY_JSON")

HEADER=$(printf '{"alg":"RS256","typ":"JWT"}' | base64 | tr '+/' '-_' | tr -d '=\n')
PAYLOAD=$(jq -nc \
  --arg iss "$CLIENT_EMAIL" \
  --arg scope "https://www.googleapis.com/auth/androidpublisher" \
  --argjson iat "$NOW" --argjson exp "$EXP" \
  '{iss:$iss, scope:$scope, aud:"https://oauth2.googleapis.com/token", iat:$iat, exp:$exp}' \
  | base64 | tr '+/' '-_' | tr -d '=\n')
SIG=$(printf '%s.%s' "$HEADER" "$PAYLOAD" \
  | openssl dgst -sha256 -sign <(printf '%s\n' "$PRIVATE_KEY") \
  | base64 | tr '+/' '-_' | tr -d '=\n')

TOKEN_URL="${PLAY_TOKEN_URL:-https://oauth2.googleapis.com/token}"
TOKEN_RESP=$(curl -sS --connect-timeout 30 --max-time 60 -X POST "$TOKEN_URL" \
  -d "grant_type=urn:ietf:params:oauth:grant-type:jwt-bearer" \
  -d "assertion=$HEADER.$PAYLOAD.$SIG")
ACCESS_TOKEN=$(printf '%s' "$TOKEN_RESP" | jq -r '.access_token // empty')
if [ -z "$ACCESS_TOKEN" ]; then
  echo "Failed to mint Play API access token: $TOKEN_RESP" >&2
  exit 1
fi

AUTH="Authorization: Bearer $ACCESS_TOKEN"
API_BASE="${PLAY_API_BASE:-https://androidpublisher.googleapis.com/androidpublisher/v3/applications/$PACKAGE_NAME}"
UPLOAD_BASE="${PLAY_UPLOAD_BASE:-https://androidpublisher.googleapis.com/upload/androidpublisher/v3/applications/$PACKAGE_NAME}"

api_call() {
  local label="$1"
  shift
  local resp_file http_code
  resp_file=$(mktemp)
  http_code=$(curl -sS --connect-timeout 30 --max-time 600 -o "$resp_file" -w '%{http_code}' "$@")
  if [ "$http_code" -lt 200 ] || [ "$http_code" -ge 300 ]; then
    echo "Play API error during $label (HTTP $http_code):" >&2
    cat "$resp_file" >&2
    rm -f "$resp_file"
    exit 1
  fi
  cat "$resp_file"
  rm -f "$resp_file"
}

# --- 1. Create edit ---
EDIT_JSON=$(api_call "create edit" -X POST "$API_BASE/edits" -H "$AUTH" -H "Content-Type: application/json" -d '{}')
EDIT_ID=$(printf '%s' "$EDIT_JSON" | jq -r '.id // empty')
[ -n "$EDIT_ID" ] || { echo "Missing edit id in response: $EDIT_JSON" >&2; exit 1; }
echo "Created Play edit: $EDIT_ID"

# Clean up uncommitted edit on failure
COMMITTED=false
cleanup_edit() {
  if [ "$COMMITTED" != "true" ] && [ -n "${EDIT_ID:-}" ]; then
    curl -sS -X DELETE "$API_BASE/edits/$EDIT_ID" -H "$AUTH" >/dev/null 2>&1 || true
  fi
}
trap cleanup_edit EXIT

# --- 2. Upload AAB bundle ---
echo "Uploading bundle: $AAB_PATH ($(du -h "$AAB_PATH" | cut -f1))"
BUNDLE_JSON=$(api_call "upload bundle" \
  -X POST "$UPLOAD_BASE/edits/$EDIT_ID/bundles?uploadType=media" \
  -H "$AUTH" \
  -H "Content-Type: application/octet-stream" \
  --data-binary "@$AAB_PATH")
VERSION_CODE=$(printf '%s' "$BUNDLE_JSON" | jq -r '.versionCode // empty')
[ -n "$VERSION_CODE" ] || { echo "Missing versionCode in bundle response: $BUNDLE_JSON" >&2; exit 1; }
echo "Uploaded bundle versionCode=$VERSION_CODE"

# --- 3. Upload ProGuard/R8 mapping (optional) ---
if [ -n "${MAPPING_PATH:-}" ] && [ -f "$MAPPING_PATH" ]; then
  echo "Uploading ProGuard mapping: $MAPPING_PATH ($(du -h "$MAPPING_PATH" | cut -f1))"
  api_call "upload mapping" \
    -X POST "$UPLOAD_BASE/edits/$EDIT_ID/apks/$VERSION_CODE/deobfuscationfiles/proguard?uploadType=media" \
    -H "$AUTH" \
    -H "Content-Type: application/octet-stream" \
    --data-binary "@$MAPPING_PATH" >/dev/null
  echo "Uploaded ProGuard mapping for versionCode=$VERSION_CODE"
fi

# --- 4. Assign bundle to track ---
if [ "$RELEASE_STATUS" = "inProgress" ] && [ -n "${USER_FRACTION:-}" ]; then
  TRACK_BODY=$(jq -nc \
    --arg track "$PLAYSTORE_TRACK" \
    --arg vc "$VERSION_CODE" \
    --arg status "$RELEASE_STATUS" \
    --argjson frac "$USER_FRACTION" \
    '{track: $track, releases: [{versionCodes: [$vc], status: $status, userFraction: $frac}]}')
else
  TRACK_BODY=$(jq -nc \
    --arg track "$PLAYSTORE_TRACK" \
    --arg vc "$VERSION_CODE" \
    --arg status "$RELEASE_STATUS" \
    '{track: $track, releases: [{versionCodes: [$vc], status: $status}]}')
fi

echo "Updating track '$PLAYSTORE_TRACK' (status=$RELEASE_STATUS, versionCode=$VERSION_CODE)"
api_call "update track" \
  -X PUT "$API_BASE/edits/$EDIT_ID/tracks/$PLAYSTORE_TRACK" \
  -H "$AUTH" \
  -H "Content-Type: application/json" \
  -d "$TRACK_BODY" >/dev/null

# --- 5. Commit edit ---
echo "Committing edit $EDIT_ID"
api_call "commit edit" -X POST "$API_BASE/edits/$EDIT_ID:commit" -H "$AUTH" >/dev/null
COMMITTED=true
echo "Successfully published versionCode=$VERSION_CODE to track '$PLAYSTORE_TRACK' ($RELEASE_STATUS)"
