# Technical contracts

Kotlin, Gradle Kotlin DSL, native Android, Compose and Material 3. Initial proposal of minSdk 26 and applicationId `dev.javiyt.blockgridrivals`. Note in the first PR the stable compatible versions actually built, including Java, Gradle, AGP, Kotlin, Compose and SDK. Keep them in the catalog, wrapper and CI configuration. Do not depend on Android Studio to run tests.

## Boundaries

- `:engine` is a pure Kotlin/JVM module. Value models, no Context, clock, I/O, Compose, coroutines or global generators. Equality by content and immutable collections toward the caller. Avoid exposing mutable arrays.
- `:app` depends on `:engine`. One Activity, one game ViewModel and one declarative interface. Constructor injection. Add Android adapters only where needed. Private persistence via typed DataStore and versioned serializer. In T29–T40 :duel is added and only the local transport described in DUELS.md is allowed. No remote backend.
- Unidirectional data flow. Views emit intents, the ViewModel serializes and publishes a single StateFlow. The engine computes. The UI represents the result. Do not execute moves during a recomposition. Drag is computed locally and each attempt carries the session identity and the turn the user saw.

## Indicative API, extendable per task

| Input | Output and responsibility |
|---|---|
| Board, Piece, Cell | Occupancy by value, normalized shape and position |
| inspect(board, shape, anchor) | Affected cells and rejection cause if any |
| resolve(placedBoard) | Clean board, line indices and union of cleared cells |
| draw(state) | Piece identifier and next generator state |
| newGame(seed), play(state, action) | Initial state or accepted/rejected result. An accepted result includes the visual delta of that move |
| hasMove(state) | Pure query independent of the stored phase |
| SessionStore | Load and save game, record and preferences together |

The stable state includes initial seed, current s, catalog/rules, board, three slots with optional IDs, turn, points, streak, mode and phase. In campaign and challenge also store content ID and version, batch index, gems, lines and challenge date if applicable. The campaign and the challenge use fixed batches and do not need a seed. Persist the schema version separately. A paused session preserves the active game. Do not store dialogs, animations, finger position or selection. If an action fails, the engine modifies neither the input state nor the next draw.

## Checks

- Fast engine with `./gradlew :engine:test`.
- Normal verification from T02 with `./scripts/check.sh`. It runs the JVM tests of both modules, debug lint and the debug APK build.
- With an emulator or device connected, `./gradlew :app:connectedDebugAndroidTest`. Keep this work separate from the fast verification. Always declare which device and which tests are missing.
- A task modifies the contracts only where necessary. If a test discovers a discrepancy between rules and code, add a regression and keep the documented rules. If the requirements themselves contradict, describe the pending decision.
