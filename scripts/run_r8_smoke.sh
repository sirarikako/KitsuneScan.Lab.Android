#!/usr/bin/env bash
# Keep Gradle status and diagnostic collection in a single shell. Emulator runner
# executes script lines in separate shells.
set -euo pipefail
report=app/build/outputs/androidTest-results/connected/release/flavors/standard
diagnostics=build/r8-smoke-diagnostics
rm -rf app/build/outputs/androidTest-results/connected/release "$diagnostics"
mkdir -p "$diagnostics"
adb logcat -b all -c || true
capture() {
    adb logcat -b all -d -v threadtime > "$diagnostics/logcat.txt" 2>&1 || true
    adb shell dumpsys activity exit-info com.kitsunescan.lab > "$diagnostics/app-exit-info.txt" 2>&1 || true
    adb shell dumpsys activity exit-info com.kitsunescan.lab.test > "$diagnostics/test-exit-info.txt" 2>&1 || true
}
trap capture EXIT
r8_status=0
bash scripts/gradle-network-retry.sh -Pr8Test=true -Pandroid.testInstrumentationRunnerArguments.class=com.kitsunescan.lab.R8ReleaseSmokeTest :app:connectedStandardReleaseAndroidTest || r8_status=$?
python scripts/verify_r8_smoke.py "$report"
test "$r8_status" -eq 0
