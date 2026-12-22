#!/bin/sh
# Run on a disposable, Loupe-claimed emulator with the debug APK installed.
# The provider consumes the request once. Only a trusted session marker permits a reset.
set -eu
if [ "$#" -lt 1 ] || [ "$#" -gt 2 ]; then
    echo "usage: $0 <serial> [scenario]" >&2
    exit 2
fi
serial=$1
id=${2-scripted-base}
case "$id" in
    ''|*[!a-z0-9-]*) echo "invalid scenario id" >&2; exit 2 ;;
esac

pkg=com.flipcash.app.android
adb -s "$serial" shell "am force-stop $pkg &&
    run-as $pkg sh -c 'umask 077 && rm -f scripted-launch.request &&
        set -C && printf %s $id:record > scripted-launch.request' &&
    am start -W -n $pkg/com.flipcash.app.MainActivity -a android.intent.action.VIEW \
        -d flipcash://e2e-scripted-login --ez ui_testing true --es e2e_scenario $id &&
    pidof $pkg"

if [ "$id" = request-pay ]; then
    echo 'Open Scripted Group, tap Pay on Sam’s $10.00 request, then swipe. Paying holds for five seconds.'
fi
