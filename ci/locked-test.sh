#!/usr/bin/env bash
# Runs the phone-only simulated ride on an emulator, turns the screen off and collects the app's own report.
set -u
PKG=com.nk450.companion
mkdir -p out
tap() { # tap the first element whose text contains $1
  for _ in 1 2 3 4 5; do
    adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; adb pull -q /sdcard/ui.xml out/ui.xml >/dev/null 2>&1
    pos=$(python3 - "$1" <<'P'
import re,sys
for n in re.findall(r'<node [^>]*>', open('out/ui.xml',encoding='utf-8').read()):
    if sys.argv[1] in (re.search(r' text="([^"]*)"',n) or [0,''])[1]:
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
adb shell am start -W -n $PKG/.MainActivity
sleep 5
tap "Test on the phone only"
sleep 20
adb exec-out screencap -p > out/1-before-lock.png
adb shell input keyevent KEYCODE_SLEEP
sleep 3; adb shell dumpsys power | grep -E "mWakefulness=|NK450" | tee out/power-while-locked.txt
sleep 117
adb shell dumpsys power | grep -E "mWakefulness=" | tee -a out/power-while-locked.txt
adb shell input keyevent KEYCODE_WAKEUP; sleep 1; adb shell wm dismiss-keyguard; sleep 4
adb exec-out screencap -p > out/2-after-unlock.png
adb shell run-as $PKG cat files/logs/nk450-log.txt > out/app-log.txt
adb logcat -d -b crash > out/crash.txt
grep "\[TEST\]" out/app-log.txt
