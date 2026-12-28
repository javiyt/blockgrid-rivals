# BlockGrid Rivals · Adventure and local Duel

Offline Android puzzle. Place pieces on the 8×8 board. Chain lines to beat your record, collect gems in 24 levels and complete a daily challenge.

The documentation includes 40 tasks. T01 creates the project. T09 offers a game by taps and T10 adds drag. T16 closes the Adventure journey, T19 activates the daily challenge and T28 prepares the local beta.

## Requirements and build (T01)

Stable versions actually built (kept in `gradle/libs.versions.toml` and `gradle/wrapper/gradle-wrapper.properties`):

| Tool | Version |
|---|---|
| JDK | 21 (OpenJDK; tested with 21.0.13) |
| Gradle (official wrapper) | 8.9 |
| AGP | 8.5.2 |
| Kotlin | 1.9.24 (Compose Compiler 1.5.14) |
| Compose BOM | 2024.06.00 |
| compileSdk / targetSdk | 34 / 34 |
| minSdk | 26 |
| build-tools | 34.0.0 |

JDK and Android SDK installation (macOS with Homebrew; on other systems use the official installers):

```sh
brew install openjdk@21
export JAVA_HOME=/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home
brew install --cask android-commandlinetools
export ANDROID_HOME=/opt/homebrew/share/android-commandlinetools
yes | "$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" --licenses
"$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" "platform-tools" "platforms;android-34" "build-tools;34.0.0"
```

Alternative: Android Studio installs the SDK and accepts licenses from its interface. Android Studio is not needed to build nor to run tests.

Clean clone and verification (from the repository root; the wrapper is executable and requires no prior Gradle):

```sh
git clone https://github.com/javiyt/blockgrid-rivals.git && cd blockgrid-rivals
./gradlew :engine:test :app:assembleDebug :app:lintDebug
python3 content/validate_levels.py
```

The debug APK is generated at `app/build/outputs/apk/debug/app-debug.apk`. `local.properties` (with `sdk.dir=...`) and the builds are excluded by `.gitignore`, as are keys and keystores.

To install on a device or emulator: `./gradlew :app:installDebug` (requires ADB and a connected device).

## Local Duel

[T29–T40](docs/DUELS.md) add 1-versus-1 games on the same WiFi, classic Bluetooth or Wi-Fi Direct, without external servers. The first LAN game is tested in T34.

## Playable content to integrate

- [24 levels and 12 shapes](content/campaign.json)
- [Solutions for tests](content/solutions.json)
- [Validator](content/validate_levels.py), runnable with `python3 content/validate_levels.py`

## Getting started with an AI

Copy this brief into a session with access to the repository.

> Work only on T01 of BlockGrid Rivals. Read AGENTS.md, docs/RULES.md, docs/ARCHITECTURE.md and docs/tasks/T01.md. If you have GitHub access, also check the [T01] issue in case it has been updated. Inspect the repository and execute the full task, including the tests you have available. Respect the scope and the acceptance criteria. When done, leave a verifiable summary and stop before T02. Do not merge nor publish the application.

In later sessions replace T01 with the chosen ID and T02 with the next one. To review a delivery use [the PR template](.github/pull_request_template.md).

## Documentation

- [Work order and dependencies](docs/PLAN.md)
- [Rules and examples](docs/RULES.md)
- [Architecture and commands](docs/ARCHITECTURE.md)
- [AI protocol](AGENTS.md)

## Milestones

- **M1 · Android foundation**. Build from a clean clone and check the project in CI.
- **M2 · Free mode**. Play by taps and drag on an 8×8 board. Check combos and game over.
- **M3 · Adventure**. Complete three chapters and 24 levels with gems and line goals.
- **M4 · Progress and daily challenge**. Preserve progress, solve the day's challenge and unlock mosaics.
- **M5 · Local beta**. Verify the balance, the smoothness and the installation of a private beta.
- **M6 · Duel on the same WiFi**. Two people solve the same level from two phones and see the same result.
- **M7 · Direct connection and testing**. Add Bluetooth, Wi-Fi Direct, rematch and daily challenge. Verify the three transports.
