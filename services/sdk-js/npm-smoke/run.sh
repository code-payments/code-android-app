#!/usr/bin/env bash
# Installs a packed @flipcash/sdk tarball in an empty directory, typechecks the example and the type
# tests against it with tsc --strict, and runs the offline smoke test. Nothing here talks to a server.
#
#   ./gradlew :services:sdk-js:assembleNpmPackage
#   (cd services/sdk-js/build/npm && npm pack --pack-destination ..)
#   services/sdk-js/npm-smoke/run.sh services/sdk-js/build/flipcash-sdk-*.tgz
set -euo pipefail

if [[ $# -ne 1 || ! -f "$1" ]]; then
  echo "usage: $0 <flipcash-sdk tarball>" >&2
  exit 2
fi
tarball="$(cd "$(dirname "$1")" && pwd)/$(basename "$1")"
here="$(cd "$(dirname "$0")" && pwd)"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT

cp "$here/package.json" "$here/tsconfig.json" "$here/types.ts" "$here/smoke.mjs" "$work/"
cp "$here/../example/arcade.ts" "$work/"
cd "$work"
npm install --no-audit --no-fund --ignore-scripts "$tarball"
npx --no-install tsc -p .
echo "tsc --strict: arcade.ts and types.ts typecheck"
node smoke.mjs
