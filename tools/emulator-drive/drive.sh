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

section "screen size"
adb shell wm size 720x1600; adb shell wm density 320
W=720; H=1600

section "cold start"
adb logcat -c
adb shell am start -W -n "$PKG/.MainActivity" | grep -E 'Status|TotalTime|WaitTime'
sleep 6
screen 01-start 30
shot 01-start
adb shell pidof "$PKG" || echo "APP NOT RUNNING"

section "import the video with the app's own button (system file picker)"
# The Android file picker is the way a real user brings a file in (the picker hands the app a grant for that one file).
adb shell content call --uri content://media/ --method scan_volume --arg external_primary >/dev/null 2>&1
sleep 2
tap_text "المكتبة"; sleep 2
tap_text "استيراد من الملفات"; sleep 4
screen 02a-picker 40
shot 02a-picker
# The file's name, not its little preview picture (that opens a "Open with" list instead of picking it).
tap_text "kadr-test.mp4"
sleep 8
screen 02-library 50
shot 02-library

section "what the app stored"
adb shell "ls -la /data/data/$PKG/files /data/data/$PKG/files/videos 2>&1 | head -30"
adb logcat -d | grep -E 'ahcrazy|Video2' | grep -v -E 'perf|StrictMode' | tail -25

section "play it from the library"
tap_text "kadr-test"; sleep 6
screen 03-player 50
shot 03-player-6s
tap_text "kadr-test" >/dev/null 2>&1 || true

section "gestures on the picture"
X1=$((W / 4)); X2=$((W * 3 / 4)); Y1=$((H * 11 / 20)); Y2=$((H * 7 / 20)); YM=$((H / 2))
adb shell input swipe $X2 $Y1 $X2 $Y2 300      # right half up: volume
sleep 1; shot 04-volume
adb shell input swipe $X1 $Y1 $X1 $Y2 300      # left half up: brightness
sleep 1; shot 05-brightness
adb shell input swipe $((W / 3)) $YM $((W * 2 / 3)) $YM 300   # sideways: seek
sleep 1; shot 06-seek
adb shell input swipe $((W / 2)) $YM $((W / 2)) $YM 1500      # hold: 2x
sleep 1; shot 07-hold

section "player controls and tools"
adb shell input tap $((W / 2)) $YM; sleep 1
screen 08-player-controls 70
shot 08-player-controls
tap_text "إعادة التشغيل" >/dev/null 2>&1; sleep 2     # the film may have ended during the gestures

section "the player's tool menu"
tap_text "أدوات المشغّل"; sleep 2
screen 09-tools 70
shot 09-tools

section "audio tracks and the subtitle stored in the film"
tap_text "مسار الصوت"; sleep 2
tap_text "العربية"; sleep 1; tap_text "تم"; sleep 2
screen 10-after-audio 40
adb shell dumpsys media.audio_flinger 2>/dev/null | head -0
tap_text "ترجمة جوه الفيديو" || { tap_text "أدوات المشغّل"; sleep 2; tap_text "ترجمة جوه الفيديو"; }
sleep 2
screen 11-embedded-subs 40
shot 11-embedded-subs
tap_text "الإنجليزية" || tap_text "English" || tap_text "eng" || true
sleep 1; tap_text "تم"; sleep 1
screen 11b-after-subs 40
tap_text "تم" >/dev/null 2>&1 || true
sleep 1

section "does a caption stay after its cue ends? (cue 3 is 8.0-12.0 s; it should still show at ~13 s and be gone at ~18 s)"
SEEK_Y=1448
seek_to() { adb shell input tap $((74 + 572 * $1 / 40)) $SEEK_Y; }
controls_on() {
  adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; adb pull /sdcard/ui.xml "$OUT/ui-c.xml" >/dev/null 2>&1
  python3 "$HERE/ui.py" has "$OUT/ui-c.xml" "موضع التشغيل" || { adb shell input tap $((W / 2)) $YM; sleep 1; }
}
controls_on
seek_to 9;  sleep 1; screen 12-at-9s 14;  shot 12-at-9s
controls_on
seek_to 13; sleep 1; screen 13-at-13s 14; shot 13-at-13s
controls_on
seek_to 18; sleep 1; screen 14-at-18s 14; shot 14-at-18s

section "app log"
diag 120

section "frames"
adb shell dumpsys gfxinfo "$PKG" | grep -E 'Total frames|Janky|50th|90th|95th|99th' | head -8

section "crashes"
adb logcat -d | grep -E 'FATAL EXCEPTION|ANR in|Process: com.ahcrazy|SIGSEGV|SIGILL|SecurityException|Permission Denial' | head -10 || true
echo "(end)"
