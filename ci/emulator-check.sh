#!/usr/bin/env bash
# Runs on the CI emulator: installs the test build, loads sample data, screenshots every screen,
# rings a real alarm with the screen off, then makes a line in the AI voice on the phone.
# The emulator draws with a software GPU, so most screenshots use the "lighter glass" look;
# one full-glass screenshot is taken at the very end.
set -uo pipefail
OUT=ci-out
mkdir -p "$OUT/screens"
PKG=com.aura.app.debug
ACT="$PKG/com.aura.app.MainActivity"
status=0

A() { timeout 40 adb "$@"; }
alive() { timeout 10 adb get-state 2>/dev/null | grep -q device; }
problem() { echo "$*" >> "$OUT/problems.txt"; status=1; }
logs() { A logcat -d 2>/dev/null; }
finish() {
  if alive; then logs > "$OUT/logcat-full.txt" || true; fi
  grep -E "Aura|AuraWeb|AndroidRuntime|FATAL|MediaPlayer|sherpa|lowmemorykiller" "$OUT/logcat-full.txt" 2>/dev/null | tail -500 > "$OUT/logcat.txt" || true
  if grep -q "FATAL EXCEPTION" "$OUT/logcat-full.txt" 2>/dev/null; then problem "app crashed"; fi
  exit $status
}
need() { alive || { problem "emulator stopped responding before: $1"; finish; }; logs > "$OUT/logcat-full.txt" || true; }
shot() { sleep "$2"; A exec-out screencap -p > "$OUT/screens/$1.png"; }
go() { A shell am start -n "$ACT" "$@" > /dev/null 2>&1; }

adb wait-for-device
A install -r -g apks/AuraTest.apk > "$OUT/install.txt" 2>&1 || problem "install failed"
A shell settings put system screen_off_timeout 600000 || true
# The emulator's own launcher sometimes stops responding under load; its "isn't responding" box would take the
# keys meant for Aura (e.g. the volume-button jaap check). Don't show system error boxes on this test phone.
A shell settings put global hide_error_dialogs 1 || true
A shell appops set "$PKG" USE_FULL_SCREEN_INTENT allow || true
A logcat -c || true

go --ez lite true --ez quiet true --ez demo true --es screen today; shot 01-today 25
need "screens"
go --es screen alarms; shot 02-alarms 5
go --es screen lines; shot 03-lines 5
go --es screen voice; shot 04-my-voice 5
go --es screen settings; shot 05-settings 5
go --es screen today --es sheet alarm; shot 06-alarm-editor 5
A shell input keyevent KEYCODE_BACK; sleep 2
go --es sheet add; shot 07-add-line 5
A shell input keyevent KEYCODE_BACK; sleep 2
go --es sheet record; shot 08-record 5
A shell input keyevent KEYCODE_BACK; sleep 2

# Dhyan: home, Gita reader, jaap (counted with the volume button), Hanuman Chalisa, Mann, breathing.
go --es screen dhyan; shot 09a-dhyan 6
need "dhyan"
go --es sheet gita; shot 09b-gita 5
A shell input keyevent KEYCODE_BACK; sleep 1
go --es sheet jaap:sitaram; sleep 5
A shell input keyevent KEYCODE_VOLUME_UP; sleep 1
A shell input keyevent KEYCODE_VOLUME_DOWN; sleep 1
shot 09c-jaap 1
A shell input keyevent KEYCODE_BACK; sleep 1
go --es sheet jaap:chalisa; shot 09d-chalisa 5
A shell input keyevent KEYCODE_BACK; sleep 1
go --es sheet mann; shot 09e-mann 5
A shell input keyevent KEYCODE_BACK; sleep 1
go --es sheet breathe; shot 09f-breathe 4
A shell input keyevent KEYCODE_BACK; sleep 1
go --es sheet sounds; shot 09g-sounds 4
A shell input keyevent KEYCODE_BACK; sleep 1
go --es screen today; sleep 2
need "after dhyan"
# Jaap with a recording: the phone plays it and counts by itself to 3, with the screen off.
go --es test_chant test.m4a; sleep 3
A shell input keyevent KEYCODE_SLEEP
for i in $(seq 1 15); do sleep 2; alive || break; if logs | grep -q "chant done count=3"; then break; fi; done
need "chant test"
grep -E "chant (started|count|done|stopped)" "$OUT/logcat-full.txt" > "$OUT/chant.txt" || true
grep -q "chant done count=3" "$OUT/logcat-full.txt" && echo "recording counted by itself to 3 with the screen off: yes" >> "$OUT/checks.txt" || problem "the recording did not count to 3 with the screen off"
A shell input keyevent KEYCODE_WAKEUP; A shell wm dismiss-keyguard; sleep 2
v=$(grep -c "jaap volume count" "$OUT/logcat-full.txt" || true)
echo "volume buttons counted in jaap: ${v:-0} of 2" >> "$OUT/checks.txt"
[ "${v:-0}" -ge 2 ] || problem "the volume buttons did not count in jaap"
need "alarm test"

# My voice: "Smooth my voice" on a bundled 12.7 s phone-like recording (quiet and loud sentences, hiss, hum
# and silence at both ends): decoded, cleaned up and re-encoded on the phone, then turned off again.
go --ez test_polish true; sleep 3
for i in $(seq 1 60); do sleep 2; alive || break; if logs | grep -q "POLISH_LONG"; then break; fi; done
need "polish test"
grep -E "POLISH_|voice polish" "$OUT/logcat-full.txt" > "$OUT/polish.txt" || true
if grep -q "POLISH_TEST ok=true smooth=true" "$OUT/polish.txt"; then
  echo "voice smoothed on the phone: yes ($(grep -o 'before=[0-9]* after=[0-9]* ms=[0-9]*' "$OUT/polish.txt" | head -1))" >> "$OUT/checks.txt"
else problem "voice smoothing did not work on the phone"; fi
grep -q "POLISH_TEST_OFF ok=true smooth=false" "$OUT/polish.txt" && echo "smoothing off puts back the recording as made: yes" >> "$OUT/checks.txt" || problem "turning smoothing off did not put the recording back"
if grep -q "POLISH_LONG ok=true" "$OUT/polish.txt"; then
  echo "a 1-minute recording smoothed in: $(grep -o 'POLISH_LONG ok=true in=[0-9]* ms=[0-9]*' "$OUT/polish.txt" | grep -o 'ms=[0-9]*') ($(grep 'voice polished' "$OUT/polish.txt" | tail -1 | grep -o '(read.*)'))" >> "$OUT/checks.txt"
else problem "the 1-minute recording was not smoothed"; fi

# Soothing sounds with the screen off: rain (a recording), brown noise and wind (made live) on a 1-minute
# sleep timer. They should keep playing with the screen off, then fade and stop by themselves.
go --ei test_sounds_min 1 --es screen today; sleep 5
A shell dumpsys notification --noredact | grep -c "aura_sounds_v1" > "$OUT/sounds-notif.txt" 2>/dev/null || true
A shell input keyevent KEYCODE_SLEEP
for i in $(seq 1 30); do sleep 4; alive || break; if logs | grep -q "sounds stopped (timer)"; then break; fi; done
A shell input keyevent KEYCODE_WAKEUP; A shell wm dismiss-keyguard; sleep 2
need "sounds test"
grep -E "sounds" "$OUT/logcat-full.txt" | grep -E " Aura " > "$OUT/sounds.txt" || true
if grep -q "sounds playing 10 s" "$OUT/sounds.txt" && grep -q "sounds stopped (timer)" "$OUT/sounds.txt"; then
  echo "sounds played with the screen off and stopped on the sleep timer: yes ($(grep -o 'rain ready in [0-9]* ms' "$OUT/sounds.txt" | head -1); notification $( [ "$(cat "$OUT/sounds-notif.txt" 2>/dev/null)" -gt 0 ] 2>/dev/null && echo shown || echo missing))" >> "$OUT/checks.txt"
else problem "soothing sounds did not play and stop as expected"; fi

# A real alarm in 25 s, app in the background, screen off. Stop by speaking: there is no
# microphone here, so the ringing screen should switch to typing by itself.
# Sounds with no timer are playing when it rings: the alarm should stop them.
go --ei test_alarm 25 --es test_stop speak --ei test_sounds_min 0; sleep 4
A shell dumpsys alarm | grep -B2 -A8 "$PKG" | head -80 > "$OUT/alarm-scheduled.txt" || true
n=$(grep -c "com.aura.app.action.FIRE" "$OUT/alarm-scheduled.txt" || true)
echo "alarms scheduled: $n" >> "$OUT/checks.txt"
[ "${n:-0}" -ge 2 ] || problem "expected the sample alarm and the test alarm to be scheduled"
A shell input keyevent KEYCODE_HOME; sleep 1
A shell input keyevent KEYCODE_SLEEP
shot 10-ring-start 33
need "ringing screen"
shot 11-ring-reading 12
shot 12-ring-more 14
shot 13-ring-respond 30
A shell dumpsys activity activities | grep -E "RingActivity|topResumedActivity" | head -10 > "$OUT/activities.txt" || true
grep -q "RingActivity" "$OUT/activities.txt" && echo "ringing screen shown: yes" >> "$OUT/checks.txt" || problem "ringing screen did not show"
A shell dumpsys notification --noredact | grep -B2 -A30 "pkg=$PKG" | head -120 > "$OUT/notification.txt" || true

# The test alarm stops itself after 2 minutes.
for i in $(seq 1 30); do sleep 5; alive || break; if logs | grep -q "auto-stop after the time limit"; then break; fi; done
need "auto-stop"
shot 14-after-stop 3
grep -q "ringing test with" "$OUT/logcat-full.txt" && echo "routine started: yes" >> "$OUT/checks.txt" || problem "the wake-up routine did not start"
grep -q "auto-stop after the time limit" "$OUT/logcat-full.txt" && echo "auto-stop: yes" >> "$OUT/checks.txt" || problem "auto-stop did not happen"
echo "audio open errors: $(grep -c -E "clip error|can't open|music error" "$OUT/logcat-full.txt")" >> "$OUT/checks.txt"
grep -q "sounds stopped (alarm)" "$OUT/logcat-full.txt" && echo "sleep sounds stopped when the alarm rang: yes" >> "$OUT/checks.txt" || problem "sleep sounds did not stop for the alarm"

# The AI voice: make a new line on the phone, offline.
A shell input keyevent KEYCODE_WAKEUP; A shell wm dismiss-keyguard; sleep 2
go --ez test_tts true --es screen today
for i in $(seq 1 60); do sleep 4; alive || break; if logs | grep -q "TTS_TEST"; then break; fi; done
need "checking the AI voice"
grep -E "TTS_TEST|voice engine loaded|tts render" "$OUT/logcat-full.txt" > "$OUT/tts.txt" || true
grep -q "TTS_TEST ok=true" "$OUT/tts.txt" && echo "AI voice line made on the phone: yes" >> "$OUT/checks.txt" || problem "AI voice did not make a line on the phone"

# Last: the full glass look (software GPU, may be slow).
go --ez lite false --es screen today; shot 20-today-glass 15
need "glass screenshot"
finish
