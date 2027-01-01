# BlockGrid Rivals · Adventure and local Duel

Offline Android puzzle. Place pieces on the 8×8 board. Chain lines to beat your record, collect gems in 24 levels and complete a daily challenge.

The documentation includes 40 tasks. T01 creates the project. T09 offers a game by taps and T10 adds drag. T16 closes the Adventure journey, T19 activates the daily challenge and T28 prepares the local beta.

## Requirements and build (T01)

Stable versions actually built (kept in `gradle/libs.versions.toml` and `gradle/wrapper/gradle-wrapper.properties`):

| Tool | Version |
|---|---|
| JDK | 21 (OpenJDK; tested with 21.0.13) |
| Gradle (official wrapper) | 9.9.4 |
| AGP | 9.5.3 |
| Kotlin | 2.5.0 (Compose Compiler ships with Kotlin) |
| Compose BOM | 2026.12.00 |
| compileSdk / targetSdk | 37.1 / 34 |
| minSdk | 26 |
| build-tools | 36.0.0 |

JDK and Android SDK installation (macOS with Homebrew; on other systems use the official installers):

```sh
brew install openjdk@21
export JAVA_HOME=/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home
brew install --cask android-commandlinetools
export ANDROID_HOME=/opt/homebrew/share/android-commandlinetools
yes | "$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" --licenses
"$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" "platform-tools" "platforms;android-37.1" "build-tools;36.0.0"
```

Alternative: Android Studio installs the SDK and accepts licenses from its interface. Android Studio is not needed to build nor to run tests.

Clean clone and verification (the script can be invoked from any directory; the wrapper is executable and requires no prior Gradle):

```sh
git clone https://github.com/javiyt/blockgrid-rivals.git && cd blockgrid-rivals
./scripts/check.sh
python3 content/validate_levels.py
```

`./scripts/check.sh` runs in this order `:engine:test`, `:duel:test`, `:app:testDebugUnitTest`, `:app:lintDebug` and `:app:assembleDebug`, and stops at the first error with a non-zero exit code. It is the same task list that the GitHub Actions `Android CI` workflow runs (T02, T29).

The debug APK is generated at `app/build/outputs/apk/debug/app-debug.apk`. `local.properties` (with `sdk.dir=...`) and the builds are excluded by `.gitignore`, as are keys and keystores.

To install on a device or emulator: `./gradlew :app:installDebug` (requires ADB and a connected device).

For a one-shot manual test loop there is `./gradlew :app:runOnEmulator`: it compiles the debug APK, boots an emulator if none is running (first AVD whose system image is installed; override with `-Pavd=<name>`), installs the APK and launches the app. If an emulator or a physical device is already connected it installs onto it directly. It is a local convenience task and is never invoked by `scripts/check.sh` or CI.

## Verification and CI

The reproducible verification lives in `scripts/check.sh`: it runs the JVM tests of the three modules (`:engine:test`, `:duel:test`, `:app:testDebugUnitTest`), the debug lint and the debug APK build, and fails at the first error. The `Android CI` workflow runs that same script, so local and CI share a single task list. The `:duel` module holds the shared challenge and the victory rules of the local duel (docs/tasks/T29.md, [docs/DUELS.md](docs/DUELS.md)); its tests can also run alone with `./gradlew :duel:test` and need no Android SDK.

The fast workflow never needs an emulator (T25). The instrumented journeys run in a separate, schedulable workflow — `Android instrumented journeys` — triggered manually or weekly, never on pull requests or pushes. It boots a headless emulator on the minimum API (26) and a recent one (34), runs the whole androidTest suite and uploads the reports, the failure screenshots and the emulator log. Locally, `scripts/instrumented.sh` runs the same suite against a connected device or emulator; the manual procedure that instrumentation cannot produce — process death in the background — is documented in [docs/MANUAL-TESTS.md](docs/MANUAL-TESTS.md).

The workflow is triggered on every `pull_request` and on every `push` to `main`, and also manually (`workflow_dispatch`). It configures a Gradle cache (the key includes the wrapper version and the `build.gradle.kts`/version catalog), cancels old runs of the same branch, has a 30-minute limit and uses only read permissions (`permissions: contents: read`).

**Repeat a run without secrets**: from the GitHub Actions tab, open the failed run and use «Re-run jobs», or trigger `Android CI` manually with `workflow_dispatch`. No token nor secret is needed in the repository; the workflow only reads the content (`contents: read`) and publishes nor deploys anything.

**Failure diagnosis**: when the CI job fails, the `verification-reports` artifact attaches the test reports (XML/HTML) of the three modules and the lint reports. Locally, the Gradle trace points to the failed task and test; the reports are in `engine/build/reports/tests`, `duel/build/reports/tests` and `app/build/reports`.

**Environment failure versus code failure**:

- `SDK location not found` or «Failed to find target with hash string 'android-37.1'»: the Android SDK is missing. Install `platforms;android-37.1` and `build-tools;36.0.0` (previous section) or define `ANDROID_HOME`/`local.properties` with `sdk.dir=...`.
- Toolchain errors («Could not determine java version», «Inconsistent JVM-target compatibility»): the active JDK is not 21. Export `JAVA_HOME` pointing to an OpenJDK 21.
- `Could not resolve ...` or very slow downloads: network or repository problem on the first run; in CI the Gradle cache avoids repeating the downloads.
- Failures with a trace over source code (test assertions, lint rules): these are code failures; fix the code, not the environment.

Note: `:app` has no unit tests yet (they are added in later tasks); `:app:testDebugUnitTest` passes empty for now and should not be interpreted as a signal of the app's behavior.

## Local Duel

[T29–T40](docs/DUELS.md) add 1-versus-1 games on the same WiFi, classic Bluetooth or Wi-Fi Direct, without external servers. The first LAN game is tested in T34.

## Playable content to integrate

- [24 levels and 12 shapes](content/campaign.json)
- [Solutions for tests](content/solutions.json)
- [Validator](content/validate_levels.py), runnable with `python3 content/validate_levels.py`

## Campaign content reader (T12)

`content/campaign.json` is the single source of the Adventure catalog. The reader is pure Kotlin/JVM in `:engine` (`dev.javiyt.blockgridrivals.engine.campaign.parseCampaign(text)`): it takes the file text, validates it and returns immutable data without I/O and without changing the content. The app layer reads the packaged asset (`AssetCampaignTextSource` in `:app`) and injects the text; the tests inject reproducible fixtures and one test re-reads the real file.

Schema of the document:

- `version`: supported version is `1`.
- `shapes`: the twelve shape codes of catalog v1, in the contractual order of indices 0–11 (identical to `ShapeCatalog`).
- `levels`: each level has `id` (unique, non-empty, `L01`–`L24` in the included campaign), `chapter` (1–3), `board` (eight rows of eight characters: `.` free, `X` block, `*` gem), `trays` (non-empty list of batches; each batch is exactly three piece indices in 0–11), `goalLines` and `goalGems` (cumulative thresholds, never negative and not both zero at the same time).

Validation also rejects: an initially complete row or column, a `goalGems` above the gems available on the board, and malformed JSON. The loader never throws: invalid content returns `CampaignLoadResult.Failure` with a list of `CampaignError(levelId, field, detail)`, so Free mode (which does not consult the catalog) stays available. The field syntax is: `json`, `version`, `shapes`, `shapes[i]`, `levels`, `levels[i]`, and per level `id`, `chapter`, `board`, `board[r]` (row length, invalid symbol or initially complete row), `trays`, `trays[b]` (batch not a triple), `trays[b][s]` (piece index out of range), `goalLines`, `goalGems`, `goals` (both thresholds zero).

Packaging: only `campaign.json` is included in the APK, copied by the Gradle task `syncCampaignAsset` (`:app`) into `app/build/generated/campaignAssets/`, which feeds the main assets source set. `solutions.json` and `validate_levels.py` are test data and never ship; verify with `unzip -l app/build/outputs/apk/debug/app-debug.apk`.

To add a level and its trace:

1. Append the level to `levels` in `content/campaign.json` (keep the single source; do not reformat or normalize the existing data).
2. Add its trace to `content/solutions.json` as a list of `[slot, row, column]` actions (zero-based; the trace must win exactly at the last action).
3. Validate the data with `python3 content/validate_levels.py`.
4. Run `./scripts/check.sh`: the JVM tests re-read the real file, so a broken level fails the build with its level ID and field.

## Getting started with an AI

Copy this brief into a session with access to the repository.

> Work only on T01 of BlockGrid Rivals. Read AGENTS.md, docs/RULES.md, docs/ARCHITECTURE.md and docs/tasks/T01.md. If you have GitHub access, also check the [T01] issue in case it has been updated. Inspect the repository and execute the full task, including the tests you have available. Respect the scope and the acceptance criteria. When done, leave a verifiable summary and stop before T02. Do not merge nor publish the application.

In later sessions replace T01 with the chosen ID and T02 with the next one. To review a delivery use [the PR template](.github/pull_request_template.md).

## Documentation

- [Work order and dependencies](docs/PLAN.md)
- [Rules and examples](docs/RULES.md)
- [Architecture and commands](docs/ARCHITECTURE.md)
- [Manual tests](docs/MANUAL-TESTS.md)
- [Game balance (T26)](docs/BALANCE.md)
- [Performance evidence (T27)](docs/performance.md)
- [Private beta (T28)](docs/BETA.md)
- [AI protocol](AGENTS.md)

## Milestones

- **M1 · Android foundation**. Build from a clean clone and check the project in CI.
- **M2 · Free mode**. Play by taps and drag on an 8×8 board. Check combos and game over.
- **M3 · Adventure**. Complete three chapters and 24 levels with gems and line goals.
- **M4 · Progress and daily challenge**. Preserve progress, solve the day's challenge and unlock mosaics.
- **M5 · Local beta**. Verify the balance, the smoothness and the installation of a private beta.
- **M6 · Duel on the same WiFi**. Two people solve the same level from two phones and see the same result.
- **M7 · Direct connection and testing**. Add Bluetooth, Wi-Fi Direct, rematch and daily challenge. Verify the three transports.
