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
    loupe tap "$serial" -id nav_wallet -waitMs 20000
    # Money renders one text node per character between the title and currency picker.
    attempts=20
    until loupe ui "$serial" | awk -F'"' '
        /#money_title/ { money = 1 }
        /#money_currencies/ { exit }
        money && /^ Text "/ { balance = balance $2 }
        END { exit balance != "$25.00" }
    '; do
        attempts=$((attempts - 1))
        if [ "$attempts" -eq 0 ]; then
            echo 'Timed out waiting for the scripted $25.00 balance' >&2
            exit 1
        fi
        sleep 0.5
    done
    loupe sequence "$serial" '[
        {"action":"tap","match":{"id":"nav_chats","waitMs":10000}},
        {"action":"tap","match":{"text":"Scripted Group","waitMs":10000}},
        {"action":"wait","match":{"desc":"From Sam","contains":true,"waitMs":10000}},
        {"action":"wait","match":{"text":"Pay $10.00","textOnly":true,"waitMs":10000}}
    ]' -noScreen
    echo 'Tap Pay on Sam’s $10.00 request, then swipe. Paying holds for five seconds.'
fi
