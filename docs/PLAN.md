# Development order

Advance by ID. Dependencies indicate direct requirements. Before moving past a milestone, check the described outcome. The task sheets are the initial specification. Tracking and reviews belong to the issues and the PR.

## M1 · Android foundation

Build from a clean clone and check the project in CI.

| ID | Deliverable | Requires |
|---|---|---|
| [T01](tasks/T01.md) | Initialize the Android project and the JVM engine | — |
| [T02](tasks/T02.md) | Unify local verification and GitHub Actions | T01 |

## M2 · Free mode

Play by taps and drag on an 8×8 board. Check combos and game over.

| ID | Deliverable | Requires |
|---|---|---|
| [T03](tasks/T03.md) | Model the 64 cells and the twelve shapes | T01 |
| [T04](tasks/T04.md) | Validate anchors and apply atomic placements | T03 |
| [T05](tasks/T05.md) | Resolve simultaneous rows and columns | T04 |
| [T06](tasks/T06.md) | Deal reproducible batches of three pieces | T03 |
| [T07](tasks/T07.md) | Resolve a move, combos, streaks and defeat | T05, T06 |
| [T08](tasks/T08.md) | Connect the engine to the ViewModel and draw the board | T07 |
| [T09](tasks/T09.md) | Play by taps, finish and start again | T08 |
| [T10](tasks/T10.md) | Add drag with precise preview | T09 |
| [T11](tasks/T11.md) | Preserve reference games and test invariants | T10 |

## M3 · Adventure

Complete three chapters and 24 levels with gems and line goals.

| ID | Deliverable | Requires |
|---|---|---|
| [T12](tasks/T12.md) | Read and validate the Adventure catalog | T11 |
| [T13](tasks/T13.md) | Resolve line and gem goals with finite batches | T12 |
| [T14](tasks/T14.md) | Replay the 24 solutions in CI | T13 |
| [T15](tasks/T15.md) | Create home and chapter map | T14 |
| [T16](tasks/T16.md) | Play the campaign and continue after each victory | T15 |

## M4 · Progress and daily challenge

Preserve progress, solve the day's challenge and unlock mosaics.

| ID | Deliverable | Requires |
|---|---|---|
| [T17](tasks/T17.md) | Define versioned saving and validate reading | T16 |
| [T18](tasks/T18.md) | Resume, pause and protect the local record | T17 |
| [T19](tasks/T19.md) | Prepare the daily challenge without a server | T18 |
| [T20](tasks/T20.md) | Save daily stamps and complete mosaics | T19 |
| [T21](tasks/T21.md) | Create a visual identity and adapt the design | T20 |
| [T22](tasks/T22.md) | Teach placing, chaining and collecting gems | T21 |
| [T23](tasks/T23.md) | Offer accessible controls without dragging | T21 |
| [T24](tasks/T24.md) | Add optional visual, haptic and sound feedback | T21 |

## M5 · Local beta

Verify the balance, the smoothness and the installation of a private beta.

| ID | Deliverable | Requires |
|---|---|---|
| [T25](tasks/T25.md) | Automate the critical Android journeys | T22, T23, T24 |
| [T26](tasks/T26.md) | Measure game balance without changing the rules | T11, T25 |
| [T27](tasks/T27.md) | Measure smoothness and consumption during a long game | T25 |
| [T28](tasks/T28.md) | Prepare and verify the installable private beta | T26, T27 |

## M6 · Duel on the same WiFi

Two people solve the same level from two phones and see the same result.

| ID | Deliverable | Requires |
|---|---|---|
| [T29](tasks/T29.md) | Define the shared challenge and the victory rules | T14, T16 |
| [T30](tasks/T30.md) | Replay and validate the rival's moves | T29 |
| [T31](tasks/T31.md) | Define the protocol and test it in memory | T30 |
| [T32](tasks/T32.md) | Design the room, the level selector and the joint exit | T31, T18 |
| [T33](tasks/T33.md) | Connect two phones over the router's WiFi | T32 |
| [T34](tasks/T34.md) | Play the simultaneous duel and confirm the score | T33 |
| [T35](tasks/T35.md) | Recover the connection without losing or repeating moves | T34 |

## M7 · Direct connection and testing

Add Bluetooth, Wi-Fi Direct, rematch and daily challenge. Verify the three transports.

| ID | Deliverable | Requires |
|---|---|---|
| [T36](tasks/T36.md) | Play over classic Bluetooth between paired phones | T35 |
| [T37](tasks/T37.md) | Play with Wi-Fi Direct without a router | T35 |
| [T38](tasks/T38.md) | Share the daily challenge and ask for a rematch | T35, T19, T20 |
| [T39](tasks/T39.md) | Automate duels and verify two real devices | T36, T37, T38, T25 |
| [T40](tasks/T40.md) | Deliver the Local Duel beta | T39, T28 |
