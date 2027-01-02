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

## JVM test tier (Robolectric, T42)

The UI journeys also run on the JVM — **no device or emulator needed**: `GameScreenTest` (the reference class of the migration) and the harness behind it run under Robolectric inside `./scripts/check.sh` (`:app:testDebugUnitTest`), the same fast gate CI runs. The configuration is `app/src/test/resources/robolectric.properties` (simulated SDK 34 = targetSdk; reference device pixel_5, 1080×2340 px ≈ 393×846 dp). The instrumented suite in `app/src/androidTest` remains the on-demand on-device tier (`scripts/instrumented.sh` above). Full documentation of the migration is T46.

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

## Journey: two phones over the router's WiFi (manual, T33)

The LAN duel (issue #33) needs **two physical phones** on the same router: NSD discovery is mDNS multicast, which the emulator's NAT does not reproduce, and the in-person fingerprint comparison is a human step. The automated coverage stops one layer below: `DuelLanJourneyTest` (instrumented) pins the LAN panels and the automatic pump loop, and the JVM `duel.lan` suite pins the real sockets, the real pairing and the real TLS on localhost.

**Prerequisites**: two physical Android phones (minSdk 26) joined to the same router WiFi; internet is **not** required (the room must work without it); the debug APK installed on both (`./gradlew :app:assembleDebug` then `adb install`).

1. **Phone A creates the room**: open the app → Duel → select L01 → *Create room*. The hosting panel shows the manual address (`ip:port`) and the room SHA-256 fingerprint.
2. **Phone B joins**: open the app → Duel → *Join room*. With discovery working, the room appears in the list; otherwise type the manual address from phone A (the AC-3 path — this works even when NSD is blocked).
3. **Compare the fingerprints in person**: both phones show the verifying-pairing panel with the two full fingerprints. If they match, *Confirm* on both phones. If they do not match, *Reject* — both phones must show a recoverable error, never a dead end.
4. **Play**: the countdown runs and both phones reach Ready; place a move — the L01 proposal crosses the LAN.
5. **Close the room** (phone A cancels or leaves): the room must stop being announced — phone B no longer sees it, and joining the old address fails with a recoverable `host-unavailable`.

**Recovery cases (AC-2)** — each one must end in a recoverable error with a reason and a way out («Try again» / Home):

- Deny the local-network access prompt on either phone.
- Reject the pairing on either phone (the other side winds down too).
- Join the address of a room that is already closed (`host-unavailable`).
- Drop the WiFi mid-room (`network-lost`).

**Diagnosis when discovery finds nothing (AC-4)**:

1. Confirm both phones are on the **same SSID and band**; many routers enable *AP/client isolation*, which blocks phone-to-phone traffic — that is a router setting and **out of T33 scope** (do not change it; record it as an environment finding).
2. Confirm the network does not block mDNS multicast (`224.0.0.251:5353`); guest networks often do.
3. Fall back to the **manual address** (AC-3): the hosting panel shows `ip:port`; the host IP is also visible in the phone's WiFi settings or via `adb shell ip addr show wlan0`.
4. Check the registration from the host phone: `adb shell dumpsys nsd` (the `_blockgrid._tcp.` registration must be listed while the room is open, and gone after closing).
5. Check reachability: `adb shell ping <host-ip>` from the joiner phone.
6. Record every step, the firmware, the router model and the outcome in the issue.

**Pending physical cases (AC-1)**: two devices on the same router without internet reaching Ready and transmitting the L01 proposal. This journey is the place to record them; until a two-phone run is executed, the AC-1 claim stays *pending manual verification* — the emulator suite cannot prove it.

## Journey: simultaneous duel on two phones (manual, T34)

The T34 duel (issue #34) builds on the T33 LAN room: the same two physical phones and the same pairing. What T34 adds is the play itself — the interactive board, the derived rival score and the confirmed result — and the acceptance criteria need **two physical phones** to be recorded.

**Prerequisites**: the T33 journey prerequisites (two physical Android phones on the same router WiFi; internet is not required; the debug APK installed on both).

1. **Create and pair the room** (T33 steps 1–3): phone A creates the L01 room, phone B joins and both confirm the fingerprints in person.
2. **Play simultaneously**: after the countdown, both phones place moves at (roughly) the same time. Each phone shows **its own board** (drag or tap) and the **rival's points** derived from verified actions — never the rival's live board.
3. **Finish first and wait**: on L01 the phone that solves the board first (the pair, 14 points) freezes its board and shows «Your board is finished — waiting for the rival» while the other keeps playing; the events keep being processed.
4. **Confirm the score**: when both boards closed, both phones show the result panel — winner, score (`Score: 14 · 16`), lines, gems and the explanation. The panel is **confirmed** only after both phones compared the canonical result («Result confirmed on both phones»); before the comparison arrives it reads **pending**, and a dropped room is **interrupted** — never decided by silence.
5. **Swap the roles** (AC-3): repeat the duel exchanging host/joiner and record both scores — the winner rule must point to the same participant in both runs.
6. **T18 data untouched** (AC-3): before and after the duel, check the Adventure progress, the daily challenge and the stamps — a duel result must not change any of them.

**Automated coverage that already exists**: `DuelPlayJourneyTest` (instrumented, runs on the emulator) pins the dragged piece surviving remote events, the own-board-only screen with the derived rival score, and the provisional vs confirmed result; the JVM suites (`DuelRoomViewModelTest`, `DuelL01Test`, `DuelSessionL01Test`) pin the 14–16 convergence to the same winner, the FINISH ordering, the dedup of simultaneous actions, the invalid release and the T18 isolation.

**Pending physical cases**: AC-1 (two phones L01 ends 14–16 pointing to the same participant even though the one with 14 finishes first), AC-2 (simultaneous actions and an invalid release on real hardware) and AC-3 (role swap with both scores recorded and the T18 data untouched). Until a two-phone run is executed these claims stay *pending manual verification* — the emulator suite cannot prove the WiFi path end to end.

## Journey: two phones over Wi-Fi Direct without a router (manual, T37)

The Wi-Fi Direct duel (issue #37) needs **two physical phones**: the P2P group formation, the group-owner negotiation and the in-person fingerprint comparison are physical steps, and the emulator's Wi-Fi stack does not reproduce a real P2P group. Internet and a router are **not** required — that is the point of the task. The automated coverage stops one layer below: `DuelWifiP2pJourneyTest` (instrumented) pins the transport selector, the nearby-phone picker, the connecting state, the shared fingerprint panel and the recoverable reasons; the JVM suites (`WifiP2pTransportTest`, `DuelRoomViewModelWifiP2pTest`) pin the seam contracts — the group-info negotiation, the documented port, the real TLS pairing and the idempotent cancel.

**Prerequisites**: two physical Android phones with `FEATURE_WIFI_DIRECT` (minSdk 26; API ≥ 33 uses `NEARBY_WIFI_DEVICES`, below API 33 `ACCESS_FINE_LOCATION`); the debug APK installed on both (`./gradlew :app:assembleDebug` then `adb install`); airplane mode **off** is not needed — just confirm neither phone is tied to a router SSID for this journey.

1. **Select the Wi-Fi Direct mode on both phones**: open the app → Duel → tap the **Wi-Fi Direct** transport selector. The discovery-permission prompt appears **now** (never before): grant it (API ≥ 33: *Nearby devices*; below: *Location*).
2. **Phone A creates the room**: select L01 → *Create room*. The picker opens — choose **phone B**. Phone A requests the P2P connection with the chosen phone (the level was pinned at creation).
3. **Phone B joins**: *Join room* → the picker lists nearby phones → choose **phone A**. B awaits the group A forms (the connecting panel names the chosen phone).
4. **Compare the fingerprints in person**: both phones show the shared verifying-pairing panel with the two full SHA-256 fingerprints (the T33 panel). If they match, *Confirm* on both phones; if not, *Reject* — both must show a recoverable error, never a dead end.
5. **Play**: the countdown runs, both phones reach Ready and the L01 proposal crosses the P2P group link (TCP over the negotiated group — the group owner listens on the documented port, the group client dials the negotiated `groupOwnerAddress`).
6. **Record the group-owner split (AC-1)**: on each phone run `adb shell dumpsys wifip2p` while the room is open and record who is the group owner. The creator and the group owner **can be different people** — the negotiation decides, never the lobby role. When the two phones allow it, record both combinations (creator = owner and creator ≠ owner).
7. **Close the room**: either phone cancels — the group the app formed or joined is withdrawn and both rooms wind down recoverably.

**Recovery cases (AC-2)** — each one must end in a recoverable error with a reason and a way out («Try again» / Home):

- Turn the Wi-Fi off on either phone before selecting the mode: the radio-off failure must offer the **system Wi-Fi settings** (the app never toggles the radio itself).
- Deny the discovery-permission prompt: the picker must not open and the room must stay out of a dead end.
- Reject the pairing on either phone: the other side winds down too (recoverable, never a hang).
- Walk one phone out of P2P range mid-pairing: the bounded waits (group formation, connect, pairing) must fail recoverably — never a hang.

**AC-2 — the incompatible device and the unrelated group**:

- A phone **without** `FEATURE_WIFI_DIRECT` (or with the discovery blocked) must still reach the lobby and every other transport (LAN, Bluetooth, simulated): selecting Wi-Fi Direct is a mode, never a gate — the other options stay offered and the app never closes.
- With a **third-party P2P group** alive (another app holding a group, or a persisted group from a previous session), cancel the duel room and check `adb shell dumpsys wifip2p`: the unrelated group must **survive** — the app withdraws only the group it formed or joined.

**AC-3 — exit, rotation and disconnection**:

- Exit the room mid-flow (picker or connecting) and create/join **another** room: the second attempt must work (the cancel is idempotent and restartable).
- **Rotate** the phone while the picker or the connecting panel is open: no duplicated peer callbacks (one room, one receiver set) and the flow continues or winds down — never a stuck state.
- Drop the P2P link mid-room (walk away or toggle Wi-Fi on one phone): the T35 recovery must take over (heartbeat silence, recovery window) — the room follows docs/DUELS.md, never a silent hang.

**Diagnosis when the picker finds nothing**:

1. Confirm both phones support Wi-Fi Direct: `adb shell pm list features | grep wifi.direct`.
2. Check the group state: `adb shell dumpsys wifip2p` (groups, owner address, connection state).
3. Check the permission grant: `adb shell dumpsys package dev.javiyt.blockgridrivals | grep -iE "nearby|location"`.
4. Record every step, the firmware, the phone models and the outcome in the issue.

**Pending physical cases (AC-1/AC-2/AC-3)**: two compatible phones completing the L01 challenge **without a router and without internet**, with the creator≠group-owner split recorded (or the simulated split of the JVM suite pointed out); the incompatible-device and unrelated-group cases; and the exit/rotation/disconnection cases. Until a two-phone run is executed these claims stay *pending manual verification* — the emulator cannot prove the P2P path end to end.

## Journey: inert empty tray slots (manual, T49)

**Why manual**: the instrumented `EmptyTraySlotTest` pins the behaviour with an injected tray and the seed-0 session, but the TalkBack announcement and the batch continuity on a real device need a human pass (the sheet allows the screen-reader pass to be recorded **or pending**).

**Prerequisites**: emulator or device (`scripts/instrumented.sh` recipe above); the debug APK installed (`./gradlew :app:installDebug`).

1. Open **Free** and place the three pieces of the first batch: tap tray slot A then an empty cell, then slot B, then slot C. After the first placement, slot A shows the gap («Slot A: empty»).
2. **Tap the gap**: nothing happens — no highlight, no selection, no cursor, and never the «That slot has no piece.» message (the engine `INVALID_SLOT` rejection is unreachable from the UI).
3. **Place the remaining pieces normally**: the board accepts them; when the three pieces are spent the next batch is dealt automatically (docs/RULES.md «Free mode») and the gaps become interactive again with today's semantics.
4. **TalkBack pass** (record or pending): with TalkBack on, focus the empty slot — it is announced as «Slot A: empty» and is **not** an action (no «double-tap to activate»); after the batch refills, the slot is announced with its piece and selecting it reads «Selected, slot A: …».
5. **Finite batches**: play an Adventure level or the daily challenge — the batches continue and the slots keep the same semantics (no replenishment rule changes).

**What this journey proves**: the gap is inert end to end on real hardware and the screen-reader contract holds; **what it cannot catch**: the announcement wording on a device with a different TalkBack version (record the output in the issue).

## Where each journey is verified

| Journey | Verification |
|---|---|
| First opening (empty store offers Free) | `PersistenceJourneyTest` (automated) |
| Load from disk («Continue» restores) | `PersistenceJourneyTest` (automated) |
| Daily challenge and stamp persistence | `PersistenceJourneyTest` + `RewardsJourneyTest` (automated) |
| Activity recreation vs process kill | `RecreationJourneyTest` (automated) + `GameViewModelSaveTest` (JVM) |
| Tutorial skip, drag in Free/Adventure, error/rejection, cross, pause, terminal + reset | the eight existing journey files (automated; see the suite report) |
| Process death in the background | **this manual journey** |
| Two phones over the router's WiFi (T33, AC-1) | **the T33 manual journey above** (pending two physical phones); UI states in `DuelLanJourneyTest`, sockets/pairing/TLS in the JVM `duel.lan` suite |
| Simultaneous duel and confirmed score (T34) | **the T34 manual journey above** (pending two physical phones); drag vs remote events, own-board priority and provisional vs confirmed in `DuelPlayJourneyTest` (automated); convergence, dedup and T18 isolation in the JVM suites |
| Two phones over Wi-Fi Direct without a router (T37, AC-1/AC-2/AC-3) | **the T37 manual journey above** (pending two physical phones); UI states in `DuelWifiP2pJourneyTest` (instrumented), group negotiation/port/TLS pairing/idempotent cancel in the JVM `duel.wifip2p` suite |
| Update over previous beta (data preservation) | **this manual journey** (T28) |
| Inert empty tray slots (T49, screen-reader pass) | **the T49 manual journey above** (TalkBack pass recorded or pending); behaviour and semantics in `EmptyTraySlotTest` (automated) |