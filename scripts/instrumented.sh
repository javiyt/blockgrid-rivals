#!/usr/bin/env bash
# Run the instrumented journey suite on a connected device or emulator
# (T25, docs/tasks/T25.md implementation point 4). The journeys live
# in app/src/androidTest and need a device: this script is the local
# counterpart of the scheduled CI workflow
# (.github/workflows/android-instrumented.yml).
#
# Usage (from the repository root):
#
#   scripts/instrumented.sh                  # all connected devices
#   ANDROID_SERIAL=emulator-5554 scripts/instrumented.sh
#
# Prerequisites: an Android SDK (ANDROID_HOME or local.properties), a
# booted device or emulator with USB debugging enabled (adb devices).
# The script fails early with a clear message when no device is
# connected instead of failing inside Gradle.
set -euo pipefail

cd "$(dirname "$0")/.."

if [ -z "${ANDROID_HOME:-}" ] && [ ! -f local.properties ]; then
    echo "No SDK location: set ANDROID_HOME or create local.properties with sdk.dir" >&2
    exit 1
fi

# Locate adb (platform-tools) the same way the Gradle plugin does.
ADB=""
for candidate in \
    "${ANDROID_HOME:-}/platform-tools/adb" \
    "$(grep -s '^sdk.dir=' local.properties | cut -d= -f2-)/platform-tools/adb"; do
    if [ -n "$candidate" ] && [ -x "$candidate" ]; then
        ADB="$candidate"
        break
    fi
done
if [ -z "$ADB" ] && command -v adb >/dev/null 2>&1; then
    ADB="adb"
fi
if [ -z "$ADB" ]; then
    echo "adb not found: install the SDK platform-tools or set ANDROID_HOME" >&2
    exit 1
fi

DEVICE_COUNT="$("$ADB" devices | grep -cw 'device$' || true)"
if [ "$DEVICE_COUNT" -eq 0 ]; then
    echo "No connected device: boot an emulator or attach one with USB debugging" >&2
    echo "($ADB devices shows none). See docs/MANUAL-TESTS.md for the emulator setup." >&2
    exit 1
fi

echo "Running the instrumented journeys on $DEVICE_COUNT device(s)..."
./gradlew --no-daemon :app:connectedDebugAndroidTest

echo "Done. Reports: app/build/reports/androidTests/"