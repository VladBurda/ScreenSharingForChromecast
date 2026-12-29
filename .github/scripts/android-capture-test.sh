#!/bin/sh
# Runs on a computer with an Android emulator: captures its screen and checks the result.
set -eu
app=io.github.vladburda.chromecastshare
apk=android/app/build/outputs/apk
adb install -r "$apk/debug/app-debug.apk"
adb install -r "$apk/androidTest/debug/app-debug-androidTest.apk"
result=0
adb shell am instrument -w "$app.test/androidx.test.runner.AndroidJUnitRunner" | tee instrument.txt
grep -q '^OK (' instrument.txt || result=1
adb logcat -d > logcat.txt
if [ $result = 1 ]; then
    grep -E "$app|ScreenCapture|ScreenStream|SoundCapture|AndroidRuntime|MediaCodec" logcat.txt | tail -80
    exit 1
fi
adb exec-out run-as "$app" cat files/capture.mp4 > capture.mp4
ffprobe -v error -show_entries stream=codec_name,profile,width,height,nb_read_packets -count_packets capture.mp4
ffmpeg -v error -xerror -i capture.mp4 -f null -
volume=$(ffmpeg -hide_banner -i capture.mp4 -map 0:a -af volumedetect -f null - 2>&1 | grep max_volume)
echo "$volume"
echo "$volume" | awk '{ exit !($(NF - 1) > -40) }' # the test activity plays a tone
