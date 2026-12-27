#!/usr/bin/env bash
# Drives the real, published APK on an emulator and prints what it sees into the CI log: the texts on each screen, a small
# screenshot of it (base64 between SHOT-BEGIN / SHOT-END markers), the app's own diagnostics log and any crash.
# No API key is used: only what runs offline is driven here (start, library, player, gestures, tracks inside a file, settings).
# Usage: drive.sh path/to/Video2-android.apk
set -u
APK=${1:?usage: drive.sh app.apk}
PKG=com.ahcrazy.video2
HERE=$(cd "$(dirname "$0")" && pwd)
OUT=${DRIVE_OUT:-$PWD/drive-out}
mkdir -p "$OUT"
export PYTHONIOENCODING=utf-8

section() { echo; echo "=== $*"; }

# A screenshot as a small JPEG in the log, so it can be read back from the job log.
shot() {
  adb exec-out screencap -p > "$OUT/$1.png"
  convert "$OUT/$1.png" -resize 450x -quality 50 "$OUT/$1.jpg"
  echo "SHOT-BEGIN $1"; base64 -w 200 "$OUT/$1.jpg"; echo "SHOT-END $1"
}

# What is on screen right now, as text.
screen() {
  adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1
  adb pull /sdcard/ui.xml "$OUT/ui-$1.xml" >/dev/null 2>&1
  echo "--- screen $1"
  python3 "$HERE/ui.py" list "$OUT/ui-$1.xml" | head -${2:-60}
}

# Tap the first thing on screen whose text or description contains $1.
tap_text() {
  adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1
  adb pull /sdcard/ui.xml "$OUT/ui-tap.xml" >/dev/null 2>&1
  local xy; xy=$(python3 "$HERE/ui.py" find "$OUT/ui-tap.xml" "$1")
  if [ -z "$xy" ]; then echo "tap '$1': not on screen"; return 1; fi
  echo "tap '$1' at $xy"; adb shell input tap $xy; return 0
}

diag() { adb shell "cat /data/data/$PKG/files/diag/diag.log 2>/dev/null" | tail -${1:-80}; }

section "device"
adb shell getprop ro.product.model; adb shell getprop ro.build.version.release; adb shell getprop ro.product.cpu.abilist
adb root >/dev/null 2>&1; sleep 2; adb wait-for-device

section "install"
adb install -r -g "$APK" 2>&1 | tail -2
adb shell pm list packages | grep "$PKG"
adb shell dumpsys package "$PKG" | grep -E 'versionName|versionCode|primaryCpuAbi' | head -3

section "test video (two audio tracks, one subtitle track inside)"
cat > "$OUT/subs.srt" <<'EOF'
1
00:00:01,000 --> 00:00:03,000
First caption of the test film

2
00:00:04,000 --> 00:00:05,200
A short one

3
00:00:08,000 --> 00:00:12,000
A longer caption that stays on screen for a while
EOF
ffmpeg -v error -y -f lavfi -i "testsrc2=size=1280x720:rate=25:duration=40" -f lavfi -i "sine=f=440:duration=40" \
  -f lavfi -i "sine=f=660:duration=40" -i "$OUT/subs.srt" -map 0:v -map 1:a -map 2:a -map 3:s \
  -c:v libx264 -preset ultrafast -pix_fmt yuv420p -c:a aac -c:s mov_text \
  -metadata:s:a:0 language=eng -metadata:s:a:1 language=ara -metadata:s:s:0 language=eng "$OUT/kadr-test.mp4"
ls -l "$OUT/kadr-test.mp4"
adb shell mkdir -p /sdcard/Movies
adb push "$OUT/kadr-test.mp4" /sdcard/Movies/kadr-test.mp4 >/dev/null
adb shell am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d file:///sdcard/Movies/kadr-test.mp4 >/dev/null 2>&1

section "cold start"
adb logcat -c
adb shell am start -W -n "$PKG/.MainActivity" | grep -E 'Status|TotalTime|WaitTime'
sleep 6
screen 01-start
shot 01-start
adb shell pidof "$PKG" || echo "APP NOT RUNNING"

section "open the video from outside (VIEW intent)"
adb shell am start -a android.intent.action.VIEW -d file:///sdcard/Movies/kadr-test.mp4 -t video/mp4 "$PKG" | tail -2
sleep 6
screen 02-player
shot 02-player-4s
sleep 3
shot 03-player-9s

section "gestures on the picture"
W=$(adb shell wm size | grep -oE '[0-9]+x[0-9]+' | tail -1); echo "screen $W"
adb shell input swipe 900 700 900 400 300      # right half up: volume
sleep 1; shot 04-volume
adb shell input swipe 200 700 200 400 300      # left half up: brightness
sleep 1; shot 05-brightness
adb shell input swipe 500 600 900 600 300      # sideways: seek
sleep 1; shot 06-seek
adb shell input swipe 600 500 600 500 1500     # hold: 2x
sleep 1; shot 07-hold

section "player tools"
screen 08-player-after 70

section "app log"
diag 120

section "frames"
adb shell dumpsys gfxinfo "$PKG" | grep -E 'Total frames|Janky|50th|90th|95th|99th' | head -8

section "crashes"
adb logcat -d | grep -E 'FATAL EXCEPTION|ANR in|Process: com.ahcrazy|SIGSEGV|SIGILL' | head -10 || true
echo "(end)"
