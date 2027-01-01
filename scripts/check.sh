#!/usr/bin/env bash
# Reproducible verification of BlockGrid Rivals (T02).
#
# Single source of the verification task list: the "Android CI" workflow
# (.github/workflows/android-ci.yml) runs this script, so that local
# and CI verification are identical by construction.
#
# - Executable and callable from any directory (it resolves the repository
#   root from the script's own path).
# - Fails on the first error with a non-zero exit code
#   (set -euo pipefail); the Gradle output is shown in full.
#
# Environment requirements: JDK 21 and Android SDK (android-37.1, build-tools
# 36.0.0), visible via JAVA_HOME/ANDROID_HOME or local.properties (see README).
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$REPO_ROOT"

# Tasks in the same order as docs/tasks/T02.md, plus the duel module
# tests of T29 (docs/tasks/T29.md: «add it to the fast check»):
# JVM tests of all three modules, debug lint and debug APK.
./gradlew --no-daemon :engine:test :duel:test :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
