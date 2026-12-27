#!/usr/bin/env bash
# Runs the app on an emulator that receives GPS fixes, turns the screen off and collects the app's own report.
set -u
PKG=com.nk450.companion
mkdir -p out
tap() { # tap the first element whose text contains $1
  for _ in 1 2 3 4 5; do
    adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; adb pull -q /sdcard/ui.xml out/ui.xml >/dev/null 2>&1
    pos=$(python3 - "$1" <<'P'
import re,sys
for n in re.findall(r'<node [^>]*>', open('out/ui.xml',encoding='utf-8').read()):
    t = (re.search(r' text="([^"]*)"',n) or [0,''])[1]
    if (t.lower() == sys.argv[1][1:].lower()) if sys.argv[1][0] == "=" else (sys.argv[1] in t):
        a,b,c,d=map(int,re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"',n).groups()); print((a+c)//2,(b+d)//2); break
P
)
    [ -n "$pos" ] && { adb shell input tap $pos; return 0; }
    sleep 3
  done
  echo "not found: $1"; return 1
}
adb install -r nk450-companion.apk
for p in ACCESS_FINE_LOCATION ACCESS_COARSE_LOCATION POST_NOTIFICATIONS NEARBY_WIFI_DEVICES; do adb shell pm grant $PKG android.permission.$p; done
adb shell svc power stayon false
adb shell settings put global hide_error_dialogs 1
python3 ci/drive.py > out/drive.txt 2>&1 & GPS=$!
sleep 5
adb shell am start -W -n $PKG/.MainActivity
sleep 4
tap "=Setup"; sleep 2; tap "=Download the offline map"; sleep 2; tap "=Wi-Fi only"
for i in $(seq 40); do sleep 6; adb shell input keyevent KEYCODE_WAKEUP; adb shell "ls -l /sdcard/Android/data/$PKG/files; dumpsys activity service DownloadManager 2>/dev/null | head -3" >> out/ls.txt 2>&1; adb shell run-as $PKG cat files/logs/nk450-log.txt | grep -qE "offline map ready|download failed|bad download" && break; done
adb exec-out screencap -p > out/0-setup-map.png

F=/sdcard/Android/data/$PKG/files
{ adb shell df -h /data; adb shell ls -l $F; adb shell "head -c 64 $F/philippines.*" | xxd
adb root; sleep 4; adb shell "ls -l /data/media/0/Android/data/$PKG/files; head -c 64 /data/media/0/Android/data/$PKG/files/philippines.*" | xxd | head -40
adb shell content query --uri content://downloads/all_downloads --projection _id:status:total_bytes:current_bytes:mimetype:uri:_data:errorMsg
curl -sIL https://download.mapsforge.org/maps/v5/asia/philippines.map; curl -sL -r 0-63 https://download.mapsforge.org/maps/v5/asia/philippines.map | xxd; } > out/diag.txt 2>&1
adb logcat -d | grep -iE "DownloadManager|DownloadThread|DownloadProvider" | tail -30 >> out/diag.txt
adb shell cat /data/data/$PKG/files/logs/nk450-log.txt > out/app-log.txt
true
