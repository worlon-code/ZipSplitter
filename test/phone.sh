#!/bin/bash
# Starts GitHub's test phone, always as good as new. Usage: phone.sh <Android's API number>
export JAVA_HOME="$JAVA_HOME_17_X64" ANDROID_AVD_HOME="$RUNNER_TEMP/avd" PATH="$ANDROID_HOME/platform-tools:$PATH"
B="$ANDROID_HOME/cmdline-tools/latest/bin"
I="system-images;android-$1;google_apis;x86_64"
if [ -d "$ANDROID_AVD_HOME/phone.avd" ]; then # this one froze
  pkill -9 qemu-system; pkill -9 adb; sleep 3
  rm -f "$ANDROID_AVD_HOME"/phone.avd/*.lock
else
  mkdir -p "$ANDROID_AVD_HOME"
  "$B/sdkmanager" --install emulator platform-tools "$I" < /dev/null | tail -3
  echo no | "$B/avdmanager" create avd -n phone -k "$I" -d pixel_6
  printf 'disk.dataPartition.size=5G\nhw.keyboard=no\n' >> "$ANDROID_AVD_HOME/phone.avd/config.ini"
fi
nohup "$ANDROID_HOME/emulator/emulator" -avd phone -wipe-data -no-window -no-audio -no-boot-anim -no-snapshot -no-metrics -gpu swiftshader_indirect -memory 3072 > emulator.log 2>&1 &
P=$!
for i in $(seq 200); do
  [ "$(timeout 20 adb shell getprop sys.boot_completed 2>/dev/null)" = 1 ] && exit 0
  kill -0 $P 2>/dev/null || break
  sleep 2
done
tail -40 emulator.log; exit 1
