#!/usr/bin/env bash
# Keep Gradle status and diagnostic collection in a single shell. Emulator runner
# executes script lines in separate shells.
set -euo pipefail
report=app/build/outputs/androidTest-results/connected/release/flavors/standard
diagnostics=build/r8-smoke-diagnostics
rm -rf app/build/outputs/androidTest-results/connected/release "$diagnostics"
mkdir -p "$diagnostics"
capture() {
    adb logcat -b all -d -v threadtime > "$diagnostics/logcat.txt" 2>&1 || true
    adb shell dumpsys activity exit-info com.kitsunescan.lab > "$diagnostics/app-exit-info.txt" 2>&1 || true
    adb shell dumpsys activity exit-info com.kitsunescan.lab.test > "$diagnostics/test-exit-info.txt" 2>&1 || true
    python3 scripts/collect_r8_linkage.py app/build > "$diagnostics/dex-and-mapping.txt" 2>&1 || echo "DEX/mapping diagnostic failed" >> "$diagnostics/dex-and-mapping.txt"
}
trap capture EXIT
# Resolve the actual Debug and Release app/test classpaths independently.
# Capture diagnostics without masking the smoke test's own exit status.
for variant in Debug Release; do
    props=()
    if [ "$variant" = Release ]; then props=(-Pr8Test=true); fi
    for suffix in RuntimeClasspath AndroidTestRuntimeClasspath; do
        configuration="standard${variant}${suffix}"
        bash scripts/gradle-network-retry.sh "${props[@]}" :app:dependencies --configuration "$configuration" > "$diagnostics/$configuration.txt" 2>&1 || echo "Dependency report failed: $configuration" >> "$diagnostics/$configuration.txt"
    done
done
adb logcat -b all -c || true
r8_status=0
bash scripts/gradle-network-retry.sh -Pr8Test=true -Pandroid.testInstrumentationRunnerArguments.class=com.kitsunescan.lab.R8ReleaseSmokeTest :app:connectedStandardReleaseAndroidTest || r8_status=$?
python scripts/verify_r8_smoke.py "$report"
test "$r8_status" -eq 0
