#!/usr/bin/env bash
# Temporary: runs the app on an emulator, takes screenshots and moves real files.
PKG=com.fileshare.app
URL=http://127.0.0.1:18080
mkdir -p shots
log() { echo "$*" | tee -a shots/result.txt; }
shot() { sleep 4; adb exec-out screencap -p > "shots/$1.png"; }
dump() { rm -f ui.xml; adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; adb pull /sdcard/ui.xml ui.xml >/dev/null 2>&1; }
node() { dump; python3 - "$PKG:id/$1" "$2" <<'PY'
import sys, re, xml.etree.ElementTree as ET
for n in ET.parse('ui.xml').iter('node'):
    if n.get('resource-id') == sys.argv[1]:
        a, b, c, d = map(int, re.findall(r'\d+', n.get('bounds')))
        print(n.get('text') if sys.argv[2] == 'text' else '%d %d' % ((a + c) // 2, (b + d) // 2))
        break
PY
}

adb install -g app/build/outputs/apk/debug/app-debug.apk || { log "FAIL install"; exit 1; }
adb logcat -c
# the emulator's own launcher can hang after boot and cover the screen
adb shell settings put global hide_error_dialogs 1
adb shell am force-stop com.google.android.apps.nexuslauncher
sleep 20
adb shell am start -W -n $PKG/.MainActivity
shot 1-idle

cp shots/1-idle.png photo.png
adb shell mkdir -p /sdcard/Pictures
adb push photo.png /sdcard/Pictures/royal-wedding-photo.png
adb shell am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d file:///sdcard/Pictures/royal-wedding-photo.png
sleep 5
MID=$(adb shell content query --uri content://media/external/images/media --projection _id:_display_name | grep royal-wedding | sed -E 's/.*_id=([0-9]+).*/\1/' | head -1)
adb shell am start -W -a android.intent.action.SEND -t image/png -d content://media/external/images/media/$MID --eu android.intent.extra.STREAM content://media/external/images/media/$MID --grant-read-uri-permission -n $PKG/.MainActivity
shot 2-sharing
PIN=$(node pin text)
adb forward tcp:18080 tcp:8080
log "media id=$MID pin=$PIN"

curl -s -m 20 -c jar -o /dev/null "$URL/?pin=$PIN"
ID=$(curl -s -m 20 -b jar $URL/api/list | python3 -c 'import sys,json;print(json.load(sys.stdin)[0]["id"])')
curl -s -m 60 -b jar -o down.png $URL/f/$ID
cmp photo.png down.png && log "PASS download from phone" || log "FAIL download from phone"

head -c 20000000 /dev/urandom > up.bin
curl -s -m 120 -b jar -T up.bin "$URL/upload?name=coronation-video.mp4"; echo
adb pull /sdcard/Download/FileShare/coronation-video.mp4 back.bin
cmp up.bin back.bin && log "PASS upload to phone" || log "FAIL upload to phone"

head -c 3000000 /dev/urandom > song.mp3
curl -s -m 60 -b jar -T song.mp3 "$URL/upload?name=morning-song.mp3"; echo
DL=/sdcard/Download/FileShare
CHOSEN=/sdcard/Documents/MyShare
top() { for i in 1 2 3 4; do adb shell input swipe 500 600 500 2100 150; done; sleep 2; }
# scroll down until the view with this id is on screen, then leave its centre in X and Y
reveal() { top; for i in 1 2 3 4 5 6 7; do read -r X Y <<< "$(node $1 center)"; if [ -n "$X" ] && [ "$Y" -lt 2150 ]; then return 0; fi; adb shell input swipe 500 1700 500 1100 600; sleep 2; done; return 1; }
tap_id() { reveal $1 && adb shell input tap $X $Y; sleep 3; }
label() { reveal folderName >/dev/null; node folderName text; }
tap_text() { dump; read -r X Y <<< "$(python3 - "$1" <<'PY'
import sys, re, xml.etree.ElementTree as ET
for n in ET.parse('ui.xml').iter('node'):
    if re.fullmatch(sys.argv[1], n.get('text') or n.get('content-desc') or '', re.I):
        a, b, c, d = map(int, re.findall(r'\d+', n.get('bounds')))
        print((a + c) // 2, (b + d) // 2)
        break
PY
)"; [ -n "$X" ] && adb shell input tap $X $Y; sleep 3; }
same() { adb pull "$1" got.bin >/dev/null 2>&1 && cmp -s "$2" got.bin; rc=$?; rm -f got.bin; return $rc; }

# 1. a real browser picks files and sends them to the app
head -c 3000000 /dev/urandom > browser-photo.jpg
head -c 25000000 /dev/urandom > browser-video.mp4
command node ci/browser.js "$URL/?pin=$PIN" shots/browser.png browser-photo.jpg browser-video.mp4 | tee -a shots/result.txt
same $DL/browser-photo.jpg browser-photo.jpg && same $DL/browser-video.mp4 browser-video.mp4 && log "PASS browser files arrived on the phone" || log "FAIL browser files on phone"
sleep 3
reveal folderName; shot 3-lists

# 2. choose another folder with the system picker
adb shell mkdir -p $CHOSEN
tap_id changeFolder
shot 6-folder-picker
tap_text 'MyShare'
tap_text '(use this folder|select)'
tap_text 'allow'
LABEL=$(label)
echo "$LABEL" | grep -q MyShare && log "PASS folder chosen: $LABEL" || log "FAIL folder choice, shows: $LABEL"
shot 7-folder-chosen
head -c 4000000 /dev/urandom > chosen.bin
curl -s -m 60 -b jar -T chosen.bin "$URL/upload?name=chosen.bin"; echo
same $CHOSEN/chosen.bin chosen.bin && log "PASS saved in chosen folder" || log "FAIL chosen folder upload"
adb shell ls $DL/chosen.bin >/dev/null 2>&1 && log "FAIL also saved in default folder" || true

# 3. the choice survives closing the app
adb shell am force-stop $PKG
sleep 2
adb shell am start -W -n $PKG/.MainActivity
sleep 4
tap_id toggle
sleep 3
top
PIN=$(node pin text)
curl -s -m 20 -c jar -o /dev/null "$URL/?pin=$PIN"
curl -s -m 60 -b jar -T chosen.bin "$URL/upload?name=after-restart.bin"; echo
same $CHOSEN/after-restart.bin chosen.bin && log "PASS folder remembered after restart" || log "FAIL after restart"

# 4. folder deleted: the file is not lost
adb shell rm -rf $CHOSEN
curl -s -m 60 -b jar -T chosen.bin "$URL/upload?name=folder-gone.bin"; echo
same $DL/folder-gone.bin chosen.bin && log "PASS falls back when folder is gone" || log "FAIL fallback"

# 5. back to the default folder
tap_id defaultFolder
LABEL=$(label)
[ "$LABEL" = "Download/FileShare" ] && log "PASS default restored" || log "FAIL default, shows: $LABEL"
top
read -r X Y <<< "$(node toggle center)"
if [ -z "$X" ]; then adb shell input swipe 500 1800 500 900 300; sleep 2; read -r X Y <<< "$(node toggle center)"; fi
adb shell input tap $X $Y
adb shell input swipe 500 300 500 2000 200
shot 4-stopped
curl -s -m 5 $URL/ >/dev/null && log "FAIL server still up after stop" || log "PASS stop sharing"

read -r X Y <<< "$(node pickFiles center)"
adb shell input tap $X $Y
shot 5-picker
adb shell dumpsys activity activities | grep -m1 -E 'ResumedActivity' | grep -qi documentsui && log "PASS file picker opens" || log "FAIL file picker"
adb shell input keyevent BACK
sleep 2

adb logcat -d -s AndroidRuntime:E > shots/crash.txt
grep -q FATAL shots/crash.txt && log "FAIL crash" || log "PASS no crash"
