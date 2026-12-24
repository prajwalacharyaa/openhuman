#!/usr/bin/env bash
# Starts the debug app on an emulator against test/page.html: every screen opens, nothing crashes, and the page and the
# phone understand each other. Pictures and log.txt land in shots/ (fake data only: the repo is public).
set -u
cd "$(dirname "$0")/.."; mkdir -p shots; bad=0; P=app.mochi.phone
touch log.txt; sudo python3 test/serve.py & sleep 1
adb root >/dev/null; sleep 3; adb wait-for-device
adb install -r -g "$1" >/dev/null || { echo "::error title=Emulator::the app did not install"; exit 1; }
shot() { sleep "${2:-3}"; adb exec-out screencap -p > "shots/$1.png"; if [ -z "$(adb shell pidof $P)" ]; then echo "::error title=Emulator::the app is gone after $1"; bad=1; fi; }
open() { adb shell am start -n "$P/.$1" "${@:2}" >/dev/null 2>&1; }
want() { if grep -q "$2" log.txt; then echo "ok   $1"; else echo "::error title=Emulator::NOT: $1"; bad=1; fi; }
open MainActivity; shot 01-setup 8
adb shell am force-stop $P
printf '%s' '<?xml version="1.0" encoding="utf-8"?><map><string name="host">10.0.2.2</string><string name="token">test</string></map>' > mochi.xml
adb push mochi.xml /data/local/tmp/mochi.xml >/dev/null; adb shell chmod 644 /data/local/tmp/mochi.xml
adb shell run-as $P mkdir -p shared_prefs; adb shell run-as $P cp /data/local/tmp/mochi.xml shared_prefs/mochi.xml
open MainActivity; shot 02-page 10
open MainActivity --es tab agents:samir; sleep 2; open MainActivity --es tab inbox; sleep 2
open MainActivity --es tab phone-settings; shot 03-settings
adb shell input keyevent 4; shot 04-back 2
adb shell input keyevent 4; sleep 2; adb shell input keyevent 4; shot 05-left 2
open MainActivity --es tab doing; shot 05b-camera 6; adb shell input keyevent 3; sleep 2; shot 05c-camera-gone-home 1; open MainActivity --es tab now; sleep 2
open MainActivity --es tab maps; shot 06-maps
open MainActivity --es tab files; shot 07-files
open MainActivity --es tab reminders; shot 08-reminders
n=9; for a in AgentsActivity BooksActivity ResearchActivity RoomActivity AbilitiesActivity ChatActivity; do open $a; shot "$(printf %02d $n)-$a"; n=$((n+1)); done
adb shell "am start -n $P/.CallActivity --es call '{\"id\":\"t1\",\"question\":\"Which bus should I book?\"}'" >/dev/null; shot 15-ringing 4
open CallActivity --ez answer true; shot 16-call 4
adb shell am force-stop $P; adb shell cmd uimode night yes; open MainActivity; shot 17-dark 7
adb shell am force-stop $P; sudo pkill -f test/serve.py; open MainActivity; shot 18-offline 8
want "the page has the phone's channel" '"bridge":true'
want "the phone says what it is" '"access":\['
want "a place opens on the page" '"to":"agents","path":"samir"'
want "the inbox opens the alerts" '"to":"alerts"'
want "looking for an update answers" '"id":1'
want "the app lock without a screen lock answers" 'Set a screen lock'
want "the page knows how tall the screen is" '"fullHeight":true'
want "back asks the page first" '"back":true'
want "the phone's dark mode reaches the page" '"dark":true'
want "and its light one" '"dark":false'
adb logcat -d -b crash > shots/crash.txt; cp log.txt shots/
# only this app's crashes count: Google's own Search app fell over once (2026-12-24)
if grep -qE "Process: $P|>>> $P" shots/crash.txt; then grep -m12 -E "Exception|Error|at app\.mochi|Caused" shots/crash.txt | sed 's/%/%25/g' | paste -sd'~' | sed 's/~/%0A/g;s/^/::error title=Crash::/'; bad=1; fi
exit $bad
