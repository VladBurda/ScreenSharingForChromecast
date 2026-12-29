#!/bin/sh
# Runs on a computer with an Android emulator: captures its screen and checks the result.
set -eu
app=io.github.vladburda.chromecastshare
apk=android/app/build/outputs/apk
mkdir -p results
adb install -r "$apk/debug/app-debug.apk"
adb install -r "$apk/androidTest/debug/app-debug-androidTest.apk"
adb logcat -c

adb shell am instrument -w "$app.test/androidx.test.runner.AndroidJUnitRunner" | tee results/test.txt
adb logcat -d > results/logcat.txt
grep -q '^OK (' results/test.txt

adb exec-out run-as "$app" cat files/capture.mp4 > results/capture.mp4
cd results
ffprobe -v error -show_entries stream=codec_name,profile,width,height,nb_read_packets -count_packets capture.mp4
ffmpeg -nostdin -v error -xerror -i capture.mp4 -f null -
volume=$(ffmpeg -nostdin -hide_banner -i capture.mp4 -map 0:a -af volumedetect -f null - 2>&1 | grep max_volume)
echo "$volume"
echo "$volume" | awk '{ exit !($(NF - 1) > -40) }' # the test activity plays a tone

# The real screen of the app opens and stays open.
adb shell am start -W -n "$app/.MainActivity"
sleep 10
adb exec-out screencap -p > main.png
adb shell pidof "$app"
