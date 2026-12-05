#!/usr/bin/env bash
set -euo pipefail

usage() {
    echo "Usage: scripts/central-icons/convert.sh [central dir]"
    echo ""
    echo "  Converts iOS's Central icons to ui/resources/src/androidMain/res/drawable/ic_central_*.xml,"
    echo "  the tray set's 1.5 px glyphs from the sibling central-light folder to ic_central_light_*.xml,"
    echo "  and regenerates CentralIcon.kt. Re-running it on the same SVGs gives the same files."
    echo ""
    echo "  central dir  the iOS asset folder of .imageset folders, default"
    echo "               ../code-ios-app/FlipcashUI/Sources/FlipcashUI/Assets/UI.xcassets/central"
    echo ""
    echo "  Needs JAVA_HOME (Java 21) and ANDROID_HOME with the command-line tools installed: the"
    echo "  conversion is the SDK's own Svg2Vector, the one Android Studio's Vector Asset import uses."
}

if [[ "${1:-}" == "-h" || "${1:-}" == "--help" ]]; then
    usage
    exit 0
fi

repo="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
central="${1:-$repo/../code-ios-app/FlipcashUI/Sources/FlipcashUI/Assets/UI.xcassets/central}"
if [[ ! -d "$central" ]]; then
    echo "No icon folder at $central" >&2
    usage >&2
    exit 1
fi

: "${ANDROID_HOME:?Set ANDROID_HOME to the Android SDK}"
lib="$ANDROID_HOME/cmdline-tools/latest/lib"
if [[ ! -d "$lib" ]]; then
    echo "No command-line tools at $lib (install cmdline-tools;latest with sdkmanager)" >&2
    exit 1
fi
java="${JAVA_HOME:+$JAVA_HOME/bin/}java"

classpath="$(find "$lib" -name '*.jar' | sort | tr '\n' ':')"
"$java" -cp "$classpath" "$repo/scripts/central-icons/CentralIcons.java" "$central" "$repo"
