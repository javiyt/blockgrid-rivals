# BlockGrid Rivals · Adventure and local Duel

Offline Android puzzle. Place pieces on the 8×8 board. Chain lines to beat your record, collect gems in 24 levels and complete a daily challenge.

The documentation includes 40 tasks. T01 creates the project. T09 offers a game by taps and T10 adds drag. T16 closes the Adventure journey, T19 activates the daily challenge and T28 prepares the local beta.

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
