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

adb install -g first.apk || { log "FAIL install"; exit 1; }
adb logcat -c
# the emulator's own launcher can hang after boot and cover the screen
adb shell settings put global hide_error_dialogs 1
adb shell am force-stop com.google.android.apps.nexuslauncher
sleep 20
adb shell am start -W -n $PKG/.MainActivity
shot 1-idle

cp shots/1-idle.png photo.png
adb shell mkdir -p /sdcard/Pictures
OLD=1552555613   # 2019-03-14 09:26:53 UTC
touch -d @$OLD photo.png
adb push photo.png /sdcard/Pictures/royal-wedding-photo.png
adb shell touch -d @$OLD /sdcard/Pictures/royal-wedding-photo.png
adb shell content call --uri content://media --method scan_file --arg /storage/emulated/0/Pictures/royal-wedding-photo.png >/dev/null 2>&1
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
curl -s -m 60 -b jar -R -D headers.txt -o down.png $URL/f/$ID
log "INFO media library date: $(adb shell content query --uri content://media/external/images/media --projection date_modified:_display_name | grep royal | tr -d '\r'); header: $(grep -i last-modified headers.txt | tr -d '\r')"
log "INFO android $(adb shell getprop ro.build.version.release | tr -d '\r'): source date $(stat -c %Y photo.png), downloaded copy $(stat -c %Y down.png)"
cmp photo.png down.png && log "PASS download from phone" || log "FAIL download from phone"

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
# centre of the view with this content description
desc() { dump; python3 - "$1" <<'PY'
import sys, re, xml.etree.ElementTree as ET
for n in ET.parse('ui.xml').iter('node'):
    if n.get('content-desc') == sys.argv[1]:
        a, b, c, d = map(int, re.findall(r'\d+', n.get('bounds')))
        print((a + c) // 2, (b + d) // 2)
        break
PY
}
same() { adb pull "$1" got.bin >/dev/null 2>&1 && cmp -s "$2" got.bin; rc=$?; rm -f got.bin; return $rc; }

# announce a file the way the web page does; prints its id
offer() { curl -s -m 20 -b jar --data-binary "$(printf '%s\t%s\t%s' "$(stat -c%s "$1")" "$(stat -c %Y "$1")000" "$2")" $URL/offer | python3 -c 'import sys,json;print(json.load(sys.stdin)[0])'; }
put() { curl -s -m 120 -b jar -o /dev/null -w '%{http_code}' -T "$1" "$URL/upload?id=$2"; }
# offer, press Download on the phone, then send
send() { local id=$(offer "$1" "$2"); sleep 2; tap_id acceptOffers; log "sent $2: HTTP $(put "$1" $id)"; }
saved() { adb shell ls $DL 2>/dev/null | tr -d '\r'; }

# 1. a real browser picks three files; the app is in the background
head -c 3000000 /dev/urandom > browser-photo.jpg
head -c 25000000 /dev/urandom > browser-video.mp4
BIG=unwanted-old-project-backup-files.zip
dated() { [ "$(adb shell stat -c %Y "$1" | tr -d '\r')" = "$2" ]; }
date_check() { if dated "$1" "$2"; then log "PASS original date kept: $3"; else log "FAIL date not kept: $3 (file $(adb shell stat -c %Y "$1" | tr -d '\r'), source $2)"; fi; }
head -c 2000000 /dev/urandom > $BIG
touch -d @$OLD browser-photo.jpg
touch -d @$((OLD + 86400)) browser-video.mp4
adb shell input keyevent HOME
sleep 2
WANT='^2 files sent to the phone\. 1 declined\.$' EARLY=shots/browser-waiting.png \
  command node ci/browser.js "$URL/?pin=$PIN" shots/browser.png browser-photo.jpg browser-video.mp4 $BIG > browser.log 2>&1 &
BROWSER=$!
for i in $(seq 1 20); do sleep 2; adb shell dumpsys notification --noredact | grep -q 'Files waiting for you' && break; done
adb shell dumpsys notification --noredact | grep -q 'Files waiting for you' && log "PASS notification while app is in background" || log "FAIL no notification"
[ -z "$(saved)" ] && log "PASS nothing saved before the phone says yes" || log "FAIL saved without asking: $(saved)"
adb shell cmd statusbar expand-notifications
shot 9-notification
tap_text 'Files waiting for you'
adb shell dumpsys activity activities | grep -m1 -E 'ResumedActivity' | grep -q $PKG && log "PASS notification opens the app" || { log "FAIL notification tap"; adb shell cmd statusbar collapse; adb shell am start -W -n $PKG/.MainActivity; }
shot 10-choose
[ "$(node acceptOffers text)" = "Download selected (3)" ] && log "PASS three files listed" || log "FAIL list, button: $(node acceptOffers text)"
[ -n "$(desc 'Download browser-photo.jpg')" ] && [ -n "$(desc 'Download browser-video.mp4')" ] && [ -n "$(desc "Download $BIG")" ] && log "PASS every file has its own Download button" || log "FAIL per-file buttons"

# a small phone (360 x 780 dp)
adb shell wm size 720x1560; adb shell wm density 320
sleep 5
shot 10b-small-phone
adb shell wm size reset; adb shell wm density reset
sleep 10
top
[ "$(node acceptOffers text)" = "Download selected (3)" ] || log "INFO ticks changed by the screen resize: $(node acceptOffers text)"

# one file with its own button
read -r X Y <<< "$(desc 'Download browser-video.mp4')"
adb shell input tap $X $Y
sleep 8
same $DL/browser-video.mp4 browser-video.mp4 && log "PASS single button downloads that file" || log "FAIL single download"
[ "$(saved | grep -c -e browser-photo -e unwanted)" = 0 ] && log "PASS the other files were not downloaded" || log "FAIL others saved too: $(saved)"
[ "$(node acceptOffers text)" = "Download selected (2)" ] && log "PASS two still waiting" || log "FAIL after single, button: $(node acceptOffers text)"
shot 11-one-downloaded

# the rest by ticking
tap_text "$BIG"
[ "$(node acceptOffers text)" = "Download selected (1)" ] && log "PASS unticked one file" || log "FAIL untick, button: $(node acceptOffers text)"
shot 12-unticked
tap_id acceptOffers
sleep 8
same $DL/browser-photo.jpg browser-photo.jpg && log "PASS ticked file downloaded" || log "FAIL ticked file"
saved | grep -q unwanted && log "FAIL unticked file was downloaded" || log "PASS unticked file not downloaded"
date_check $DL/browser-photo.jpg $OLD "photo from the browser, default folder"
date_check $DL/browser-video.mp4 $((OLD + 86400)) "video from the browser, default folder"
top
shot 13-after-download
tap_id declineOffers
wait $BROWSER
tee -a shots/result.txt < browser.log
saved | grep -q unwanted && log "FAIL declined file was saved" || log "PASS declined file not saved"
top
[ -z "$(node acceptOffers center)" ] && log "PASS list cleared" || log "FAIL list still shown"
reveal folderName; shot 3-lists

# sending without the phone's approval is refused
head -c 100000 /dev/urandom > early.bin
EID=$(offer early.bin early.bin)
CODE=$(put early.bin $EID)
[ "$CODE" = 403 ] && ! saved | grep -q early && log "PASS upload before approval refused" || log "FAIL early upload: HTTP $CODE"
tap_id declineOffers

# 2. choose another folder with the system picker
adb shell mkdir -p $CHOSEN
tap_id changeFolder
shot 6-folder-picker
tap_text 'MyShare'
sleep 3
dump; grep -qi 'files in documents' ui.xml && tap_text 'MyShare'
tap_text '(use this folder|select|allow access to.*)'
tap_text 'allow'
LABEL=$(label)
# if the picker stayed in Documents, that is the chosen folder: check the files there
case "$LABEL" in *MyShare*) ;; */Documents) CHOSEN=/sdcard/Documents; log "INFO picker chose Documents itself" ;; esac
echo "$LABEL" | grep -q -e MyShare -e Documents && log "PASS folder chosen: $LABEL" || log "FAIL folder choice, shows: $LABEL"
shot 7-folder-chosen
head -c 4000000 /dev/urandom > chosen.bin
touch -d @$OLD chosen.bin
send chosen.bin chosen.bin
same $CHOSEN/chosen.bin chosen.bin && log "PASS saved in chosen folder" || log "FAIL chosen folder upload"
date_check $CHOSEN/chosen.bin $OLD "chosen folder"
cp browser-photo.jpg holiday.jpg; touch -d @$OLD holiday.jpg
send holiday.jpg holiday.jpg
same $CHOSEN/holiday.jpg holiday.jpg && log "PASS photo saved in chosen folder" || log "FAIL photo in chosen folder"
date_check $CHOSEN/holiday.jpg $OLD "photo in chosen folder"
reveal folderName; shot 7b-received-notes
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
send chosen.bin after-restart.bin
same $CHOSEN/after-restart.bin chosen.bin && log "PASS folder remembered after restart" || log "FAIL after restart"

# 4. folder deleted: the file is not lost
adb shell rm -rf $CHOSEN
send chosen.bin folder-gone.bin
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


# a newer build with the same key installs over this one; a different key does not
adb install -r -g update.apk 2>&1 | grep -q Success && log "PASS update installs over the old app" || log "FAIL update install"
adb shell dumpsys package $PKG | grep -q 'versionCode=100 ' && log "PASS new version in place" || log "FAIL version after update"
adb install -r other-key.apk > other.txt 2>&1
grep -q -E 'UPDATE_INCOMPATIBLE|signatures do not match' other.txt && log "PASS a different key is refused, as expected" || log "FAIL other key: $(cat other.txt)"
