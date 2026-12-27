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
# GPS as the phone would deliver it: parked in Balanga for 45 s, then speeding up to 80 km/h heading north.
( python3 - <<'P'
import subprocess, time
lat, lon, t0 = 14.6781, 120.5404, time.time()
while True:
    t = time.time() - t0
    kmh = 0 if t < 60 else min(80, (t - 60) * 2)
    lat += kmh / 3.6 / 111320
    subprocess.run(['adb', 'emu', 'geo', 'fix', f'{lon:.6f}', f'{lat:.6f}', '20', '10', f'{kmh / 1.852:.1f}'], stdout=subprocess.DEVNULL)
    time.sleep(1)
P
) & GPS=$!
sleep 5
adb shell am start -W -n $PKG/.MainActivity
sleep 5
tap "Start on the phone only"
sleep 15
adb exec-out screencap -p > out/1-parked.png
tap "Search a destination"; adb shell input text "Orani%sBataan"; adb shell input keyevent KEYCODE_ENTER; sleep 8
adb exec-out screencap -p > out/1b-search.png
tap "Orani" ; sleep 3
adb exec-out screencap -p > out/1c-destination.png
adb shell input keyevent KEYCODE_SLEEP
sleep 3; adb shell dumpsys power | grep -E "mWakefulness=|NK450" | tee out/power-while-locked.txt
sleep 117
adb shell dumpsys power | grep -E "mWakefulness=" | tee -a out/power-while-locked.txt
adb shell input keyevent KEYCODE_WAKEUP; sleep 1; adb shell wm dismiss-keyguard; sleep 4
adb exec-out screencap -p > out/2-after-unlock.png
adb shell run-as $PKG cat files/logs/nk450-log.txt > out/app-log.txt
adb logcat -d -b crash > out/crash.txt
kill $GPS
grep "\[TEST\]" out/app-log.txt
