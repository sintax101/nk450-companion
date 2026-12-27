#!/usr/bin/env bash
# Runs the app on an emulator that receives GPS fixes, turns the screen off and collects the app's own report.
set -u
PKG=com.nk450.companion
mkdir -p out
tap() { # tap the first element whose text contains $1
  for _ in 1 2 3 4 5 6; do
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
    adb shell input swipe 500 1700 500 1100 400; sleep 1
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
for i in $(seq 80); do sleep 6; adb shell input keyevent KEYCODE_WAKEUP; adb shell run-as $PKG cat files/logs/nk450-log.txt | grep -qE "offline map ready|download gave up|bad download" && break; done
adb exec-out screencap -p > out/0-setup-map.png
tap "=Ride"; sleep 2
tap "Use on the phone only"
sleep 12
# A place that has only a name, as Google Maps shares it, then a dropped pin with an exact position.
adb shell "am start -n $PKG/.MainActivity -a android.intent.action.SEND -t text/plain --es android.intent.extra.TEXT 'Bataan Provincial Capitol, Balanga, Bataan'"
sleep 9
adb exec-out screencap -p > out/1-shared-name.png
adb shell "am start -n $PKG/.MainActivity -a android.intent.action.SEND -t text/plain --es android.intent.extra.TEXT 'https://maps.google.com/?q=14.6905,120.5452'"
sleep 4
tap "=Navigate"
sleep 8
adb exec-out screencap -p > out/2-route.png
tap "=Setup"; sleep 1; tap "Map colors"; sleep 1; tap "=Ride"; sleep 1
touch /tmp/go
for i in 1 2 3 4; do sleep 7; adb exec-out screencap -p > out/3-riding-$i.png; done
adb shell input keyevent KEYCODE_SLEEP
sleep 2; adb shell dumpsys power | grep "mWakefulness=" | tee out/power-while-locked.txt
for i in $(seq 60); do sleep 5; grep -q arrived out/drive.txt && break; done
adb shell dumpsys power | grep "mWakefulness=" | tee -a out/power-while-locked.txt
sleep 4
adb shell input keyevent KEYCODE_WAKEUP; sleep 1; adb shell wm dismiss-keyguard; sleep 4
adb exec-out screencap -p > out/4-arrived.png
# Handlebar: the bike's buttons arrive as volume changes. Then the ride screen and gas stations.
tap "=Next screen"; sleep 3; adb exec-out screencap -p > out/4c-ride-screen.png; tap "=Next screen"
tap "=Zoom out"; tap "=Zoom out"; sleep 6; adb exec-out screencap -p > out/4d-zoomed-out.png
tap "=Gas stations"; sleep 8; adb exec-out screencap -p > out/4e-fuel.png; adb shell input keyevent KEYCODE_BACK; sleep 1
tap "=Setup"; sleep 1; tap "=Use the handlebar buttons"; sleep 5; adb exec-out screencap -p > out/4f-setup-low.png
adb shell input keyevent KEYCODE_VOLUME_UP; sleep 3; adb shell input keyevent KEYCODE_VOLUME_DOWN; sleep 3
adb shell input keyevent KEYCODE_MEDIA_PLAY_PAUSE; sleep 2; tap "=Use the handlebar buttons"; sleep 1; tap "=Ride"; sleep 20
# A new destination, then a gas station on the way.
adb shell "am start -n $PKG/.MainActivity -a android.intent.action.SEND -t text/plain --es android.intent.extra.TEXT 'https://maps.google.com/?q=14.6781,120.5404'"
sleep 4; tap "=Navigate"; sleep 8
for _ in 1 2 3; do adb shell input swipe 500 700 500 1700 300; done; sleep 1
tap "=Gas stations"; sleep 5; tap " km"; sleep 2; adb exec-out screencap -p > out/4g-stop.png; tap "=Stop here, then continue"; sleep 8
adb exec-out screencap -p > out/4h-stop-route.png
for _ in 1 2 3; do adb shell input swipe 500 700 500 1700 300; done; sleep 1
tap "=Stop"; sleep 3
tap "=Trips"; sleep 8; adb exec-out screencap -p > out/5-trips.png
tap " km, "; sleep 8; adb exec-out screencap -p > out/6-trip.png
adb shell input keyevent KEYCODE_BACK; sleep 1
fill() { # odometer, liters, price
  tap "=Add a fill-up"; sleep 2
  adb shell input text $1; adb shell input keyevent KEYCODE_TAB; adb shell input text $2; adb shell input keyevent KEYCODE_TAB; adb shell input text $3
  tap "=Save"; sleep 2
}
tap "=Bike"; sleep 2; fill 5000 11 650; fill 5250 10 600
tap "=Add a maintenance reminder"; sleep 2; adb shell input text Chain; adb shell input keyevent KEYCODE_TAB; adb shell input text 500; adb shell input keyevent KEYCODE_TAB; adb shell input text 0; tap "=Save"; sleep 2
 adb exec-out screencap -p > out/7-bike.png
tap "=Setup"; sleep 2; adb exec-out screencap -p > out/8-setup.png
# Google's map view without a key: it must open, stay empty and never break the app. Then back to our own map.
adb shell am broadcast -n $PKG/.TestBikeReceiver --ez google true >/dev/null; sleep 2
tap "=Ride"; sleep 15; adb exec-out screencap -p > out/9-google.png
tap "=Trips"; sleep 2; tap "=Ride"; sleep 3; tap "=Use on the phone only"; sleep 12; adb exec-out screencap -p > out/9b-google-ride.png; tap "=Stop"; sleep 2
# The bike switches on while the app is closed and the phone is locked.
adb shell pm grant $PKG android.permission.ACCESS_BACKGROUND_LOCATION
adb shell dumpsys deviceidle whitelist +$PKG >/dev/null
adb shell input keyevent KEYCODE_HOME; sleep 2; adb shell input keyevent KEYCODE_SLEEP; sleep 90
adb shell am broadcast -n $PKG/.TestBikeReceiver --ez backup true >/dev/null; sleep 3
adb shell am broadcast -n $PKG/.TestBikeReceiver >/dev/null; sleep 40
adb shell run-as $PKG cat files/logs/nk450-log.txt > out/app-log.txt
adb logcat -d -b crash > out/crash.txt
kill $GPS
cat out/drive.txt; grep -E "\[(TEST|NAV|SHARE|TRIP|GOOGLE|AUTO|RIDE|MAP|KEYS|FUEL)\]" out/app-log.txt
grep -q "\[NAV\] arrived" out/app-log.txt && grep -q "auto=true" out/app-log.txt && grep -q "offline map ready" out/app-log.txt && grep -q "same after restore: true, wrong file refused: true" out/app-log.txt
