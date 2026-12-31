# BlockGrid Rivals · Manual tests

The critical Android journeys are automated: the instrumented suite in `app/src/androidTest` runs on a connected device or emulator, and the `Android instrumented journeys` workflow runs it on a schedule (T25). This document covers the two things automation cannot do alone: how to run the suite on a reproducible emulator, and the one journey that the instrumentation cannot produce — **process death in the background** — as a manual, reproducible procedure.

## Running the automated journeys

Prerequisites: an Android SDK (`ANDROID_HOME` or `local.properties` with `sdk.dir=...`) and a booted device or emulator with USB debugging enabled (`adb devices` lists it as `device`).

```bash
scripts/instrumented.sh                          # every connected device
ANDROID_SERIAL=emulator-5554 scripts/instrumented.sh   # one device
```

The script runs `./gradlew --no-daemon :app:connectedDebugAndroidTest` and fails early with a clear message when no device is connected. Reports land in `app/build/reports/androidTests/` (HTML/XML) and `app/build/outputs/androidTest-results/`.

**Screenshots on failure**: when a journey fails, `ScreenshotOnFailureRule` writes a best-effort PNG under the app's external files directory. Retrieve it with:

```bash
adb pull /sdcard/Android/data/dev.javiyt.blockgridrivals/files/t25-screenshots/
```

The rule is strictly best-effort: a capture problem never masks the real failure, and the HTML/XML reports remain the primary failure artifacts.

For the performance measurement of a long game (smoothness and consumption — T27), see [Performance evidence](performance.md) and the `scripts/perf.sh` driver documented there; it reuses the same device-detection contract as `scripts/instrumented.sh`.

## Reproducible emulator setup

The CI job self-scripts the AVD with the SDK command line tools only (no Android Studio). The same recipe works locally — verified on an arm64 host with the `android-34/google_apis/arm64-v8a` and `android-26/google_apis/arm64-v8a` images, and on CI with the `x86_64` variants:

```bash
sdkmanager --install "platform-tools" "emulator" "system-images;android-34;google_apis;arm64-v8a"
echo "no" | avdmanager create avd --name t25 \
  --package "system-images;android-34;google_apis;arm64-v8a" --device pixel_5 --force
emulator -avd t25 -no-window -no-audio -no-boot-anim -gpu swiftshader_indirect &
adb wait-for-device
# wait until boot completes (the loop exits as soon as the property is 1)
until [ "$(adb shell getprop sys.boot_completed | tr -d '\r')" = "1" ]; do sleep 5; done
```

Use the **pixel_5** profile (1080×2340): the level-detail journeys need a screen of that height — on a 1920px profile the play button falls below the fold and three existing tests fail (verified on API 26: an AVD setup requirement, not an API behaviour).

Freeze the animations so the journeys are deterministic (the CI job does the same):

```bash
adb shell settings put global window_animation_scale 0
adb shell settings put global transition_animation_scale 0
adb shell settings put global animator_duration_scale 0
```

On an x86_64 host or runner, swap the image for `system-images;android-34;google_apis;x86_64` (CI also verifies the minimum API with `android-26;google_apis;x86_64`; both APIs are verified locally with the arm64 images).

## Journey: process death in the background (manual)

**Why manual**: the instrumentation cannot kill its own process. The automated suite covers the closest analogues — Activity recreation through the saveable registry (`RecreationJourneyTest`, with `StateRestorationTester`) and a brand-new `GameViewModel` over the real DataStore store (`PersistenceJourneyTest`, the instrumented analogue of the JVM `GameViewModelSaveTest`). The true process death — the system tearing the activity stack down while the app is in the background — is this journey.

**Procedure** (emulator or device, app installed via `./gradlew :app:installDebug`):

1. **Cold start** the app from the launcher icon. Home offers the plain **Free** entry (first opening: no saved session).
2. **Play one piece**: tap **Free**, tap tray slot A, then tap an empty cell. The points header updates and the cell shows *occupied*. The save transaction runs inside the move (D3), so the document is already on disk.
3. **Background the app**: `adb shell input keyevent KEYCODE_HOME`.
4. **Kill the process in the background**: `adb shell am kill dev.javiyt.blockgridrivals`. `am kill` only kills cached/background processes — that is exactly the background-death scenario; it is a no-op while the app is in the foreground.
5. **Verify the process is gone**: `adb shell pidof dev.javiyt.blockgridrivals` prints nothing.
6. **Reopen the app** from the launcher icon (cold start, not from recents).
7. **Expected result**: Home offers **«Continue»** — the process did not restore anything on its own. Tapping it opens the Free game with the board, points, turn, streak and tray exactly as they were before the kill, restored from the DataStore document on disk.
8. **Contrast**: from a killed session, **«New game»** starts a fresh session while the saved one stays offered; the record persists in both cases.

**What this journey proves**: the save document survives the process; a fresh process starts new and offers the saved session only after the load lands; «Continue» applies the full session (the whole `GameState` round-trips). **What it cannot catch**: a kill landing *during* the save write — the atomic writer of the save store is covered by the JVM tests instead.

## Journey: update over a previous beta (manual, T28)

**Why manual**: the instrumentation cannot install two different APKs in a single run. This journey verifies that data (record, tray, map progress, stamps) survives an update via `adb install -r` when the signature and applicationId remain the same.

**Prerequisites**:
- A device or emulator with USB debugging enabled (`adb devices` lists it as `device`)
- The beta variant built with a test key outside Git (see [docs/BETA.md](BETA.md))
- `keystore.properties` present for signed builds (optional; unsigned builds cannot test updates)

**Procedure**:

1. **Create test key** (if not already present):
   ```bash
   mkdir -p "$HOME/.blockgrid"
   keytool -genkeypair -v \
     -keystore "$HOME/.blockgrid/beta-test.jks" \
     -alias beta-test \
     -keyalg RSA -keysize 2048 -validity 10000 \
     -storepass beta-test-password -keypass beta-test-password \
     -dname "CN=BlockGrid Beta Test, OU=Testing, O=Local, L=Local, C=ES"
   ```

2. **Configure signing** (optional, for update testing):
   ```bash
   # Create keystore.properties in repo root (gitignored)
   cat > keystore.properties <<EOF
   storeFile=$HOME/.blockgrid/beta-test.jks
   storePassword=beta-test-password
   keyAlias=beta-test
   keyPassword=beta-test-password
   EOF
   ```

3. **Build rehearsal APK** (baseline for update):
   ```bash
   ./gradlew :app:assembleBeta -Pblockgrid.versionCode=1
   # Record SHA-256: shasum -a 256 app/build/outputs/apk/beta/app-beta.apk
   ```

4. **Install clean**:
   ```bash
   adb install app/build/outputs/apk/beta/app-beta.apk
   ```

5. **Play in airplane mode** (generate data):
   ```bash
   adb shell svc wifi disable
   adb shell svc data disable
   ```
   - Open the app from launcher
   - Play Free mode: make moves to generate a record
   - Play Adventure: progress through level map
   - Complete Daily challenge: earn a stamp
   - Close the app: `adb shell am kill dev.javiyt.blockgridrivals.beta`

6. **Reopen and verify data persists**:
   ```bash
   adb shell monkey -p dev.javiyt.blockgridrivals.beta -c android.intent.category.LAUNCHER 1
   ```
   - Verify record, tray, map progress, and stamps are preserved
   - Take screenshots or logs as evidence

7. **Build update APK** (higher versionCode, same signature):
   ```bash
   ./gradlew :app:assembleBeta -Pblockgrid.versionCode=2
   # Record SHA-256: shasum -a 256 app/build/outputs/apk/beta/app-beta.apk
   ```

8. **Update over previous beta**:
   ```bash
   adb install -r app/build/outputs/apk/beta/app-beta.apk
   ```

9. **Verify data preservation**:
   - Open the app
   - Verify record, tray, map progress, and stamps are preserved
   - Take screenshots or logs as evidence (before/after comparison)

10. **Restore connectivity**:
    ```bash
    adb shell svc wifi enable
    adb shell svc data enable
    ```

**Expected result**: All data (record, tray, map progress, stamps) survives the update. The applicationId `dev.javiyt.blockgridrivals.beta` and signature remain the same, so Android preserves the app's data directory.

**What this journey proves**: Data persistence across updates when signature and applicationId match. **What it cannot catch**: Data loss if the signature or applicationId changes (which would be a bug, not a feature).

**Evidence required (AC-1)**: Document before/after with screenshots or logs showing data preservation. Record commit, version, variant, SHA-256, tested device, and open failures (AC-3).

## Where each journey is verified

| Journey | Verification |
|---|---|
| First opening (empty store offers Free) | `PersistenceJourneyTest` (automated) |
| Load from disk («Continue» restores) | `PersistenceJourneyTest` (automated) |
| Daily challenge and stamp persistence | `PersistenceJourneyTest` + `RewardsJourneyTest` (automated) |
| Activity recreation vs process kill | `RecreationJourneyTest` (automated) + `GameViewModelSaveTest` (JVM) |
| Tutorial skip, drag in Free/Adventure, error/rejection, cross, pause, terminal + reset | the eight existing journey files (automated; see the suite report) |
| Process death in the background | **this manual journey** |
| Update over previous beta (data preservation) | **this manual journey** (T28) |