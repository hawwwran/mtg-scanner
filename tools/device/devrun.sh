#!/usr/bin/env bash
# tools/device/devrun.sh N: the full device test suite, keeping the app in front (the vivo's
# cached-app freezer stops the instrumentation process otherwise) and closing it after (the
# camera heats the phone). Gradle output goes to temp/device_runN.log.
cd "$(dirname "$0")/../.."
mkdir -p temp
N=$1
adb logcat -c
./gradlew :app:connectedDebugAndroidTest --no-parallel --max-workers=2 > temp/device_run$N.log 2>&1 &
G=$!
until adb logcat -d -s TestRunner:I | grep -q "run started"; do sleep 5; kill -0 $G 2>/dev/null || break; done
while kill -0 $G 2>/dev/null; do
  adb shell am start -n com.hawwwran.mtgscanner.debug/com.hawwwran.mtgscanner.MainActivity >/dev/null 2>&1
  for i in $(seq 12); do sleep 5; kill -0 $G 2>/dev/null || break; done
done
wait $G; echo "gradle exit=$?"
adb shell am force-stop com.hawwwran.mtgscanner.debug
./gradlew --stop -q
tail -5 temp/device_run$N.log
adb logcat -d -s VisualMatchTest:I PhotoRecognitionTest:I | grep -E "FAIL|WRONG|wrong|right|passed|failed|Summary|total" | tail -25
