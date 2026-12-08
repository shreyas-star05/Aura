#!/usr/bin/env bash
# Runs on the CI emulator: installs the test build, loads sample data, screenshots every screen,
# makes a line in the AI voice on the phone, then rings a real alarm with the screen off.
set -uo pipefail
OUT=ci-out
mkdir -p "$OUT/screens"
PKG=com.aura.app.debug
ACT="$PKG/com.aura.app.MainActivity"
status=0

shot() { sleep "$2"; adb exec-out screencap -p > "$OUT/screens/$1.png"; }
go() { adb shell am start -n "$ACT" "$@" > /dev/null 2>&1; }
problem() { echo "$*" >> "$OUT/problems.txt"; status=1; }

adb wait-for-device
adb install -r -g apks/AuraTest.apk > "$OUT/install.txt" 2>&1 || problem "install failed"
adb shell settings put system screen_off_timeout 600000 || true
adb shell appops set "$PKG" USE_FULL_SCREEN_INTENT allow || true
adb logcat -c

go; shot 00-first-launch 12
go --ez demo true --es screen today; shot 01-today 10
go --es screen alarms; shot 02-alarms 4
go --es screen lines; shot 03-lines 4
go --es screen voice; shot 04-my-voice 4
go --es screen settings; shot 05-settings 4
go --es screen today --es sheet alarm; shot 06-alarm-editor 4
adb shell input keyevent KEYCODE_BACK; sleep 2
go --es sheet add; shot 07-add-line 4
adb shell input keyevent KEYCODE_BACK; sleep 2
go --es sheet record; shot 08-record 4
adb shell input keyevent KEYCODE_BACK; sleep 2

# The AI voice: make a new line on the phone, offline.
go --ez test_tts true
for i in $(seq 1 80); do sleep 3; if adb logcat -d | grep -q "TTS_TEST"; then break; fi; done
adb logcat -d | grep -E "TTS_TEST|voice engine loaded|tts render" > "$OUT/tts.txt" || true
grep -q "TTS_TEST ok=true" "$OUT/tts.txt" && echo "AI voice line made on the phone: yes" >> "$OUT/checks.txt" || problem "AI voice did not make a line on the phone"

# A real alarm in 25 s, app in the background, screen off. Stop by speaking: there is no
# microphone here, so the ringing screen should switch to typing by itself.
go --ei test_alarm 25 --es test_stop speak; sleep 3
adb shell dumpsys alarm | grep -B2 -A8 "$PKG" | head -80 > "$OUT/alarm-scheduled.txt" || true
n=$(grep -c "com.aura.app.action.FIRE" "$OUT/alarm-scheduled.txt" || true)
echo "alarms scheduled: $n" >> "$OUT/checks.txt"
[ "${n:-0}" -ge 2 ] || problem "expected the sample alarm and the test alarm to be scheduled"
adb shell input keyevent KEYCODE_HOME; sleep 1
adb shell input keyevent KEYCODE_SLEEP
shot 10-ring-start 33
shot 11-ring-reading 12
shot 12-ring-more 14
shot 13-ring-respond 30
adb shell dumpsys activity activities | grep -E "RingActivity|topResumedActivity" | head -10 > "$OUT/activities.txt" || true
grep -q "RingActivity" "$OUT/activities.txt" && echo "ringing screen shown: yes" >> "$OUT/checks.txt" || problem "ringing screen did not show"
adb shell dumpsys notification --noredact | grep -B2 -A30 "pkg=$PKG" | head -120 > "$OUT/notification.txt" || true

# The test alarm stops itself after 2 minutes.
for i in $(seq 1 40); do sleep 5; if adb logcat -d | grep -q "auto-stop after the time limit"; then break; fi; done
shot 14-after-stop 3

adb logcat -d > "$OUT/logcat-full.txt" 2>/dev/null || true
grep -E "Aura|AuraWeb|AndroidRuntime|FATAL|MediaPlayer|sherpa" "$OUT/logcat-full.txt" | tail -500 > "$OUT/logcat.txt" || true
grep -q "ringing test with" "$OUT/logcat-full.txt" && echo "routine started: yes" >> "$OUT/checks.txt" || problem "the wake-up routine did not start"
grep -q "auto-stop after the time limit" "$OUT/logcat-full.txt" && echo "auto-stop: yes" >> "$OUT/checks.txt" || problem "auto-stop did not happen"
echo "audio open errors: $(grep -c -E "clip error|can't open|music error" "$OUT/logcat-full.txt")" >> "$OUT/checks.txt"
if grep -q "FATAL EXCEPTION" "$OUT/logcat-full.txt"; then problem "app crashed"; fi
exit $status
