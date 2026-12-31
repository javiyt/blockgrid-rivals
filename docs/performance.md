# Performance evidence (T27)

Smoothness and consumption during a long game, per the
[T27 task sheet](tasks/T27.md). Every number below was produced by
`scripts/perf.sh` running on the reference emulator profile; the method, the
raw tool output and a verdict per acceptance criterion are recorded here.
Two full runs were recorded back to back (run-1 and run-2) to show the
variance; both completed the full schedule.

> **Emulator-only (AC-3).** These numbers describe the emulator
> (`sdk_gphone64_arm64`, API 34, 60 Hz), **never a physical device**. The
> physical-device test stays **pending**. Two caveats apply to every figure
> in this document:
>
> 1. The emulator rasterizes with software (no physical GPU), so frame times
>    are not representative of a physical device.
> 2. The automated journey generates instrumentation load a real user does
>    not: each placement and each UI probe costs an `adb shell input` event
>    and a `uiautomator dump`, both of which add frame pressure. The frame
>    statistics therefore measure the app *under measurement load*.

## Method

### Command

```sh
./scripts/perf.sh                      # full run: build, sign, install, measure
PERF_SKIP_BUILD=1 ./scripts/perf.sh    # reuse the already-installed APK
PERF_OUT=build/perf/run-N ./scripts/perf.sh   # choose the output directory
```

The script is plain bash plus `adb`, `python3` and `awk` — no new
dependencies, no network access, no telemetry, no new permissions. It only
reads device state (`dumpsys`, `uiautomator dump`, `input`, file `stat` /
hash) and writes into its output directory. It performs, in order:

1. **Build and install.** `:app:assembleRelease` (the profileable optimized
   build — `isProfileable = true` in `app/build.gradle.kts`), signed with the
   local debug keystore. Signing with the debug key is a measurement
   convenience only; **T28 owns the real publication signing**. The signed
   APK is installed and the app data is wiped (`pm clear`) so every run starts
   from a deterministic fresh state.
2. **Phase A — drag I/O verification** (see below).
3. **Phase B — the journey** (see below), which is where the frame, memory
   and Activity statistics are accumulated.
4. **Phase C — capture.** `dumpsys gfxinfo` frame statistics, a final
   `dumpsys meminfo` snapshot, the final ActivityRecord count, and the
   `summary.txt` / `environment.txt` files.

### The journey (Phase B)

A scripted play session that exercises the game the way the task sheet asks:
drags, line completions (crosses), mode changes, ten pauses and five
restarts. Every tap target is resolved at runtime from `uiautomator dump`
content-descriptions and text — **no hardcoded pixel coordinates** — so the
journey follows the documented `pixel_5` reference profile (1080×2340,
60 Hz, density 440) without brittle constants.

The schedule, in order:

| Step | What happens | Counter |
|---|---|---|
| `ensure_restarts` | Plays Free sessions to natural game over; each end panel is restarted ("Another game" / "Retry") until five restarts are earned. Total play time is bounded (25 min) so the run always terminates. | restarts → 5 |
| pause + resume | Back returns to Home (the session is auto-saved); Free resumes it. | pause → 1 |
| short play segment | Keeps a game alive for the next pause. | — |
| pause + resume | Second pause inside a Free session. | pause → 2 |
| `mode_adventure` | Home → Adventure → L01 → play → pause inside the campaign session → re-enter → pause → Home. | mode change → 1, pause → 3 |
| `mode_daily` | Home → Daily → play → pause inside → Home. | mode change → 2, pause → 4 |
| pauses 5–10 | Six more pause/resume cycles inside Free sessions, each preceded by a short play segment. | pause → 10 |

During play, every fourth action is a **drag** (a finger swipe across the
board) rather than a tap placement, and a bounded **cross hunt** probes for a
line-completing anchor (the engine marks it `line` on the anchor description)
until the journey records its first line completion. Placement uses the T23
cursor as a non-destructive targeting strategy when a blind tap is refused.
When every strategy refuses the selected piece, the journey rotates the
selection to another non-empty slot and retries once: the engine only ends the
game when **no** tray piece fits, so a piece that fits nowhere may sit next to
a placeable one (observed during development).

### Measurements

- **Frame times (AC-1).** `adb shell dumpsys gfxinfo <pkg>` after the journey:
  total frames, janky frames, the 50th/90th/95th/99th percentile frame times
  and the slow-frame counters (`Slow UI thread`, `Frame deadline missed`).
  The counter is reset at the start of the run so the statistics cover the
  measured session.
- **Memory evolution.** `adb shell dumpsys meminfo <pkg>` snapshots (the
  `TOTAL` Pss line) at journey start, after first entry, after the restarts
  and at the end. The first column of the `TOTAL` line is the total Pss in KB.
- **Activity accumulation (AC-2).** `adb shell dumpsys activity activities`,
  counting the live `ActivityRecord` entries for the package in the task's
  history (`Hist.*ActivityRecord{…}`) plus the task `sz=` size. Recorded at
  first entry, after the restarts and at the end. A leak would show as a
  growing record count or task size across restarts.
- **Drag I/O (Phase A).** Two independent checks that finger movement neither
  writes to disk nor runs `hasMove`:
  - *Static:* the engine's `hasMove` (`engine/.../Game.kt`) is referenced only
    by `app/.../save/SaveValidator.kt` at save-load time and by its test. The
    `GameScreen.kt` drag path calls only `BoardGeometry.dragAnchorAt` and
    `onDragAnchorChange` — pure view state; the engine and persistence are
    touched only on `onDragRelease`.
  - *Runtime:* a background sampler hashes the save file every ~0.5 s while a
    finger swipe moves across the board. Before the swipe the script settles
    the baseline (it waits until two consecutive hashes agree, bounded) so the
    accepted placement's asynchronous write cannot land inside the window.
    Samples strictly before `t_cmd + 7.5 s` are "during movement" (the 8 s
    swipe's release cannot precede `t_cmd + 8.0 s`, so the 0.5 s margin is
    safe). The hash must be invariant across every in-window sample; the write
    that submits the move is expected only after release, and since the save
    transaction enqueues synchronously on acceptance, a move accepted
    mid-movement would write in-window. **No UI dump runs during the gesture**:
    a mid-swipe dump fails while the input pipeline is busy and has been
    observed to cut the injected gesture short, which would submit a
    legitimate write inside the window through no fault of the drag path.
    After the release the script waits for the hash to settle again and
    records the post-release turn counter: the release submission is the only
    expected state change.

## Environment

Captured by the script (`environment.txt`):

| Field | Value |
|---|---|
| Date (UTC) | 2026-12-31T10:24:34Z (run-1); 2026-12-31T11:28:14Z (run-2) |
| Device | sdk_gphone64_arm64 (emulator) |
| Build | userdebug |
| API / Android | 34 / 14 |
| Display | sdk_gphone64_arm64-userdebug 14 UE1A.230829.050 12077443 dev-keys |
| Refresh rate | 60.000004 Hz |
| ABI | arm64-v8a |
| GPU (EGL) | emulation (software rasterization) |
| App version | 0.1.0 |
| Build variant | release (`isProfileable=true`, `isMinifyEnabled=false`) |
| Save access | root (emulator `userdebug`) |
| Emulator only | yes |

## Results

Both runs completed the full schedule (`schedule_complete=FULL`): five
restarts, ten pauses and two mode changes, with drags and line completions
on the way. The raw logs live under `build/perf/run-1/` and
`build/perf/run-2/` (gitignored; attach them to the PR).

### Journey counters (summary.txt)

| Counter | run-1 | run-2 |
|---|---|---|
| Journey wall time | 1849 s (~30.8 min) | 1745 s (~29.1 min) |
| Placements | 121 | 130 |
| Drags (finger swipes) | 38 | 43 |
| Restarts | 5 | 5 |
| Pauses | 10 | 10 |
| Mode changes (Adventure, Daily) | 2 | 2 |
| Max streak / max points (single session) | 1 / 101 | 2 / 142 |
| Line completions (crosses) | yes — via dense row packing (`max_streak=1` proves a line was cleared; the dedicated cursor hunt never confirmed an anchor, so run-1's summary printed `cross_landed=NO` under the pre-fix flag) | yes — via the dedicated hunt (`cross landed (streak=2)`, summary `cross_landed=YES`) |
| Schedule | FULL | FULL |

Note on the run-1 flag: the engine only increments the streak on a move
that clears at least one line (docs/RULES.md step 3), so `max_streak=1`
proves a cross happened in run-1 even though the hunt flag read NO. The
script now derives `cross_landed` from the streak as well (fixed after
run-1; run-2 used the fixed flag).

### Frame times (`dumpsys gfxinfo`, reset before the journey)

| Metric | run-1 | run-2 |
|---|---|---|
| Total frames rendered | 5815 | 3980 |
| Janky frames | 2671 (45.93%) | 2020 (50.75%) |
| p50 frame time | 24 ms | 25 ms |
| p90 frame time | 38 ms | 40 ms |
| **p95 frame time** | **46 ms** | **48 ms** |
| p99 frame time | 73 ms | 77 ms |
| Slow UI thread | 781 | 682 |
| Frame deadline missed | 2671 | 2020 |
| Missed Vsync | 192 | 191 |
| High input latency | 4445 | 2771 |

The two runs agree on the shape of the distribution (p50 ≈ 24–25 ms,
p95 ≈ 46–48 ms): the median frame fits the 60 Hz budget, the tail does
not. The absolute frame counts differ because the journeys differ in
length and screen mix (Home/map idle time renders no game frames); the
percentiles are the comparable signal.

### Memory evolution (`dumpsys meminfo`, TOTAL Pss in KB)

| Snapshot | run-1 | run-2 |
|---|---|---|
| journey-start (cold launch) | 50190 | 50577 |
| after first entry (Home + first game) | 55280 | 55348 |
| after phase A (first drag session) | 59665 | 59104 |
| after the five restarts | 62691 | 68369 |
| after the pause/mode segment | 69721 | 67207 |
| journey-end | 64677 | 63854 |

Both runs show the same curve: Pss climbs from ~50 MB at cold start to a
peak of ~68–70 MB during the journey (asset/JIT warm-up plus transient
UI state), then **drops at the end** (~64 MB, GC reclaim). The growth is
bounded and the end value is below the peak — there is no unbounded
accumulation across the five restarts. (The emulator's TOTAL Pss includes
the framework baseline; the app-attributable delta is the climb plus the
transient state, not the absolute figure.)

### Activity accumulation (`dumpsys activity activities`, AC-2 method)

| Point | run-1 | run-2 |
|---|---|---|
| After first entry | 1 ActivityRecord (task sz=1) | 1 ActivityRecord (task sz=1) |
| After the five restarts | 1 ActivityRecord | 1 ActivityRecord |
| Journey end | 1 ActivityRecord | 1 ActivityRecord |

### Drag I/O (phase A, runtime + static)

| Check | run-1 | run-2 |
|---|---|---|
| Save hash samples during finger movement | 16 in-window, **all equal to the pre-swipe baseline** | 14 in-window, **all equal to the pre-swipe baseline** |
| Save hash after release | changed (release submission) | changed (release submission) |
| Turn counter | 1 → 2 (release accepted) | 1 → 2 (release accepted) |
| Verdict | no disk write during movement; no `hasMove` on the drag path | no disk write during movement; no `hasMove` on the drag path |

Static evidence (unchanged between runs): the engine's `hasMove`
(`engine/.../Game.kt:402`) is referenced by production app code only in
`app/.../save/SaveValidator.kt` (save-load coherence) and its test; the
`GameScreen.kt` drag path calls only `BoardGeometry.dragAnchorAt` and
`onDragAnchorChange` (pure view state), and the engine/persistence are
touched only on `onDragRelease`.

## Acceptance criteria

### AC-1 — p95 below 32 ms at 60 Hz (initial target)

**Not met on the reference emulator, and the cause is recorded** (the
sheet accepts an honest measurement plus a stated cause):

- Measured p95: **46 ms (run-1)** and **48 ms (run-2)** at 60 Hz — above
  the 32 ms target. p50 is 24–25 ms, inside the budget; the tail is the
  problem, consistently across both runs.
- **Cause 1 — software rasterization.** The emulator has no physical GPU
  (`gpu_egl=emulation`); the GPU percentiles (4950 ms at p90+ in both
  runs) are a swiftshader artifact, and frames are missed on the CPU
  raster path (`Frame deadline missed` equals the janky count in both
  runs). Emulator frame times are not representative of a physical
  device (AC-3).
- **Cause 2 — measurement load.** Every journey action pays an
  `adb shell input` event plus a `uiautomator dump` (~2 s each); the
  `High input latency` counters (4445/5815 and 2771/3980 frames — 76%
  and 70% of all frames) show the input pipeline saturated by the
  harness itself. The statistics measure the app *under measurement
  load*, an upper bound on jank, not a clean user session.
- The physical-device test stays **pending** (AC-3): the same
  `scripts/perf.sh` run on the reference physical device is the
  remaining step before this target can be judged on real hardware.

### AC-2 — no sustained accumulation of Activities or effects after restarting

**Method recorded:** `adb shell dumpsys activity activities`, counting
the live `Hist.*ActivityRecord{…}` entries for the package plus the task
`sz=` size, captured after first entry, after the five restarts and at
the end; plus `dumpsys meminfo` TOTAL Pss snapshots across the same
points. A leak would show as a growing record count, task size or Pss
curve.

**Result:** ActivityRecords stay at **1** (single-Activity app) and task
`sz=` at **1** at every point in both runs — no accumulation across the
five restarts. Memory climbs during warm-up and transient play state
(peak ~68–70 MB) and drops at journey end (~64 MB) in both runs; there
is no unbounded growth. Session effects do not persist across restarts:
each restart builds a fresh session in-process (the recorded per-run
maxima — streak 1–2, points 101–142 — are single-session values, not
cumulative).

### AC-3 — emulator-only limit, physical test pending

Only an emulator was available for this task. Every figure above is labelled
as emulator data; none is presented as a physical-device measurement. The
physical-device test is **pending** and must be repeated on the reference
physical device before the local-beta sign-off, using the same
`scripts/perf.sh` command.

## Reproducing

```sh
# With an emulator (or device) attached and ANDROID_HOME set:
./scripts/perf.sh                       # writes build/perf/run-<ts>/
cat build/perf/run-*/summary.txt        # the verdicts and counters
```

Raw artifacts per run (`build/perf/run-N/`, gitignored — attach to the PR
rather than committing them): `summary.txt`, `environment.txt`,
`gfxinfo-journey.txt`, `meminfo.log`, `drag-samples.log`,
`activity-after-restarts.txt`, `run.log`.

## Limitations and next step

- **Instrumentation load.** The journey's `adb input` + `uiautomator dump`
  traffic inflates frame pressure relative to touch-only play. The frame
  statistics are therefore an upper bound on jank, not a clean user-session
  measurement.
- **Emulator GPU.** Software rasterization; see AC-3.
- **Journey duration.** A natural Free-mode game over requires the 8×8 board
  to fill completely (the `dot` piece fits any gap), so five restarts take
  many minutes of scripted play — the recorded runs took ~29–31 min wall
  time for the whole schedule (the sheet's "two-minute journey" is the
  nominal play segment; the ten pauses and five restarts necessarily
  stretch it). The restart loop is bounded (25 min of play) and the
  achieved restart count is reported honestly in `summary.txt` (5/5 in
  both runs).
- **Next step.** T28 (publication signing and release pipeline) depends on
  T26 and T27; T26 already landed at the base (`9ad20c2`), so with this
  evidence recorded T27 is complete and T28 is unblocked once T27 lands.