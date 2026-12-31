#!/usr/bin/env bash
# T27 (docs/tasks/T27.md): repeatable measurement journey for smoothness
# and consumption — the local driver behind docs/performance.md.
#
# What it does (one invocation = one recorded run):
#   1. Builds the profileable optimized build (:app:assembleRelease),
#      signs it with the debug keystore and installs it (skippable with
#      PERF_SKIP_BUILD=1 when the APK is already installed).
#   2. Resets `dumpsys gfxinfo`, then runs the fixed journey schedule:
#      drags across the board, placements that can complete lines
#      (crosses), Home→Free/Adventure/Daily mode changes, ten Back
#      pauses and five restarts («Another game» / «Retry»).
#   3. Captures the evidence: gfxinfo frame percentiles (p50/p95, slow
#      frames), `dumpsys meminfo` snapshots across the journey,
#      `dumpsys activity` ActivityRecord count before/after the five
#      restarts, and the save-file hash/mtime invariance while the
#      finger moves (no disk write during drag movement).
#   4. Writes every raw log and a parsed summary under PERF_OUT
#      (default build/perf/run-<timestamp>/; build/ is gitignored —
#      attach the raw logs to the PR, summarize in docs/performance.md).
#
# Usage (from the repository root):
#
#   scripts/perf.sh                        # build + install + one run
#   PERF_SKIP_BUILD=1 scripts/perf.sh      # reuse the installed APK
#   ANDROID_SERIAL=emulator-5554 scripts/perf.sh
#
# Knobs (environment):
#   PERF_SERIAL / ANDROID_SERIAL  device serial (default: first device)
#   PERF_SKIP_BUILD=1             skip the Gradle build + install step
#   PERF_OUT=DIR                  output directory for the raw logs
#   PERF_CAP_SECONDS=N            reserved for the schedule cap (the
#                                 journey ends when its criteria finish)
#
# Prerequisites: JDK 21, Android SDK (ANDROID_HOME or local.properties),
# python3 on the host, and a booted device or emulator with USB
# debugging (adb devices). The script fails early with a clear message
# when no device is connected (the same contract as instrumented.sh).
# With only an emulator it warns that the physical test stays pending
# (T27 AC-3) and never presents emulator numbers as device numbers.
#
# Coordinates are not hardcoded: every tap target is resolved at
# runtime from `uiautomator dump` (content descriptions of the cells
# and tray slots, text of the buttons), so the journey adapts to the
# connected screen instead of assuming fixed pixel_5 coordinates.
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$REPO_ROOT"

PKG="dev.javiyt.blockgridrivals"
MAIN_ACTIVITY="$PKG/.app.MainActivity"
SAVE_REL="files/game_save.preferences_pb"

SERIAL="${PERF_SERIAL:-${ANDROID_SERIAL:-}}"
SKIP_BUILD="${PERF_SKIP_BUILD:-0}"
OUT_DIR="${PERF_OUT:-$REPO_ROOT/build/perf/run-$(date -u +%Y%m%dT%H%M%SZ)}"

mkdir -p "$OUT_DIR"
RUN_LOG="$OUT_DIR/run.log"
SUMMARY="$OUT_DIR/summary.txt"
: > "$RUN_LOG"
: > "$SUMMARY"

log() { echo "$@" | tee -a "$RUN_LOG"; }

# ---------------------------------------------------------------- adb ---

ADB=""
for candidate in \
    "${ANDROID_HOME:-}/platform-tools/adb" \
    "$(grep -s '^sdk.dir=' local.properties | cut -d= -f2-)/platform-tools/adb"; do
    if [ -n "$candidate" ] && [ -x "$candidate" ]; then ADB="$candidate"; break; fi
done
if [ -z "$ADB" ] && command -v adb >/dev/null 2>&1; then ADB="adb"; fi
if [ -z "$ADB" ]; then
    echo "adb not found: install the SDK platform-tools or set ANDROID_HOME" >&2
    exit 1
fi

ADB_BASE=("$ADB")
if [ -n "$SERIAL" ]; then ADB_BASE+=(-s "$SERIAL"); fi

DEVICE_COUNT="$("${ADB_BASE[@]}" devices | grep -cw 'device$' || true)"
if [ "$DEVICE_COUNT" -eq 0 ]; then
    echo "No connected device: boot an emulator or attach one with USB debugging" >&2
    echo "(${ADB_BASE[*]} devices shows none). See docs/MANUAL-TESTS.md." >&2
    exit 1
fi
if [ "$DEVICE_COUNT" -gt 1 ] && [ -z "$SERIAL" ]; then
    echo "Several devices connected; set PERF_SERIAL/ANDROID_SERIAL to pick one" >&2
    exit 1
fi

sh_dev() { "${ADB_BASE[@]}" shell "$@"; }

MODEL="$(sh_dev getprop ro.product.model | tr -d '\r')"
BUILD_TYPE="$(sh_dev getprop ro.build.type | tr -d '\r')"
EMULATOR_ONLY=0
case "$MODEL $BUILD_TYPE" in
    *sdk_gphone*|*Emulator*|*google_vsoc*|*userdebug*)
        EMULATOR_ONLY=1
        log "WARNING: emulator-only environment ($MODEL, $BUILD_TYPE)."
        log "AC-3: the physical-device test stays pending; these numbers"
        log "describe the emulator, never a physical device."
        ;;
esac

# Freeze the system animations so the journey is deterministic and
# `uiautomator dump` can reach an idle UI (the same convention as
# docs/MANUAL-TESTS.md and the instrumented CI job). Best effort: on a
# device where the setting is not writable the journey continues.
for scale in window_animation_scale transition_animation_scale animator_duration_scale; do
    sh_dev settings put global "$scale" 0 >/dev/null 2>&1 || true
done

# ------------------------------------------------------- build/install ---

if [ "$SKIP_BUILD" != "1" ]; then
    log "== Building the profileable optimized build (:app:assembleRelease)"
    ./gradlew --no-daemon :app:assembleRelease 2>&1 | tee -a "$RUN_LOG"
    APK="app/build/outputs/apk/release/app-release-unsigned.apk"
    [ -f "$APK" ] || { echo "release APK not found: $APK" >&2; exit 1; }

    # Profileable release APKs are unsigned; sign with the local debug
    # keystore so the device can install it (measurement only — T28
    # owns the real publication signing).
    KS="${ANDROID_DEBUG_KEYSTORE:-$HOME/.android/debug.keystore}"
    if [ ! -f "$KS" ]; then
        log "== Creating the local debug keystore ($KS)"
        keytool -genkeypair -keystore "$KS" -storepass android \
            -keypass android -alias androiddebugkey \
            -keyalg RSA -keysize 2048 -validity 10000 \
            -dname "CN=Android Debug,O=Android,C=US" >>"$RUN_LOG" 2>&1
    fi
    SIGNED="$OUT_DIR/app-release-signed.apk"
    cp "$APK" "$SIGNED"
    APKSIGNER=""
    for candidate in \
        "${ANDROID_HOME:-}/build-tools/34.0.0/apksigner" \
        "$(grep -s '^sdk.dir=' local.properties | cut -d= -f2-)/build-tools/34.0.0/apksigner"; do
        if [ -n "$candidate" ] && [ -x "$candidate" ]; then APKSIGNER="$candidate"; break; fi
    done
    if [ -z "$APKSIGNER" ]; then APKSIGNER="$(command -v apksigner || true)"; fi
    [ -n "$APKSIGNER" ] || { echo "apksigner not found (build-tools)" >&2; exit 1; }
    "$APKSIGNER" sign --ks "$KS" --ks-pass pass:android \
        --ks-key-alias androiddebugkey --key-pass pass:android "$SIGNED" \
        >>"$RUN_LOG" 2>&1
    log "== Installing the signed profileable release APK"
    "${ADB_BASE[@]}" install -r "$SIGNED" >>"$RUN_LOG" 2>&1
fi

# Fresh save for reproducibility (best effort; needs the shell permission).
sh_dev pm clear "$PKG" >>"$RUN_LOG" 2>&1 || log "(pm clear not available; keeping existing data)"

# Root lets the script read the private save file directly (emulators
# with google_apis images). Without root the drag I/O check degrades to
# run-as (debuggable builds only) and then to "skipped" — never faked.
ROOTED=0
if sh_dev id -u 2>/dev/null | grep -q '^0$'; then
    ROOTED=1
else
    # `adb root` is a host-side adb subcommand (it restarts adbd as
    # root); `adb shell root` would run a nonexistent device command.
    "${ADB_BASE[@]}" root >>"$RUN_LOG" 2>&1 || true
    sleep 3
    "${ADB_BASE[@]}" wait-for-device >>"$RUN_LOG" 2>&1 || true
    # The adbd restart can leave the shell briefly unavailable; retry
    # the uid check a few times before giving up on root.
    root_try=0
    while [ "$root_try" -lt 5 ]; do
        if sh_dev id -u 2>/dev/null | grep -q '^0$'; then ROOTED=1; break; fi
        root_try=$((root_try + 1))
        sleep 2
    done
fi

SAVE_ACCESS="none"
SAVE_PATH=""
if [ "$ROOTED" = "1" ]; then
    SAVE_ACCESS="root"
    SAVE_PATH="/data/data/$PKG/$SAVE_REL"
elif sh_dev run-as "$PKG" true >>"$RUN_LOG" 2>&1; then
    SAVE_ACCESS="run-as"
fi
save_stat() {
    if [ "$SAVE_ACCESS" = "root" ]; then
        # adb shell does not preserve quotes: pass the whole command as
        # one string so the device shell parses the pipes inside -c.
        sh_dev "stat -c '%Y|%s' '$SAVE_PATH'" 2>/dev/null || echo "missing"
    elif [ "$SAVE_ACCESS" = "run-as" ]; then
        sh_dev "run-as $PKG stat -c '%Y|%s' '$SAVE_REL'" 2>/dev/null || echo "missing"
    else
        echo "no-access"
    fi
}
save_hash() {
    if [ "$SAVE_ACCESS" = "root" ]; then
        sh_dev sha256sum "$SAVE_PATH" 2>/dev/null | cut -d' ' -f1 || echo "missing"
    elif [ "$SAVE_ACCESS" = "run-as" ]; then
        sh_dev run-as "$PKG" sha256sum "$SAVE_REL" 2>/dev/null | cut -d' ' -f1 || echo "missing"
    else
        echo "no-access"
    fi
}

# ----------------------------------------------------------- UI layer ---

UI_XML="$OUT_DIR/ui.xml"
dump_ui() {
    local try
    for try in 1 2 3; do
        if sh_dev uiautomator dump /sdcard/ui.xml >/dev/null 2>&1 \
            && sh_dev cat /sdcard/ui.xml > "$UI_XML" 2>/dev/null \
            && grep -q "<node" "$UI_XML"; then
            return 0
        fi
        sleep 0.5
    done
    return 1
}

# The parser turns the dump into one line per fact (pipe-delimited):
#   SCREEN=<home|game|map|detail|launcher|other>
#   TURN=<n>  POINTS=<n>  STREAK=<n>
#   HAS=<key>=<0|1>            fixed text needles
#   BTN=<text>|<cx>|<cy>       nearest clickable ancestor of a text node
#   CELL=<r>|<c>|<cx>|<cy>|<empty|occupied|anchor_ok|blocked>
#   SLOT=<i>|<cx>|<cy>|<0|1 empty>|<0|1 selected>|<name>|<WxH>|<pattern>
PY_PARSER='
import re, sys, os, xml.etree.ElementTree as ET

PKG = os.environ["PKG"]
path = sys.argv[1]
try:
    root = ET.parse(path).getroot()
except ET.ParseError:
    print("SCREEN=other"); sys.exit(0)

nodes = list(root.iter("node"))
parent = {}
for p in nodes:
    for c in p:
        parent[c] = p

def attrs(n):
    return n.attrib

pkg_nodes = [n for n in nodes if attrs(n).get("package", "") == PKG]
if not pkg_nodes:
    print("SCREEN=launcher"); sys.exit(0)

def bounds(n):
    m = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", attrs(n).get("bounds", ""))
    if not m:
        return None
    return tuple(map(int, m.groups()))

def center(n):
    b = bounds(n)
    if not b:
        return None
    return (b[0] + b[2]) // 2, (b[1] + b[3]) // 2

def clickable_ancestor(n):
    cur = n
    while cur is not None:
        if attrs(cur).get("clickable") == "true":
            return cur
        cur = parent.get(cur)
    return None

texts = {}
for n in pkg_nodes:
    t = attrs(n).get("text", "")
    if t:
        texts.setdefault(t, n)

def has_btn(name):
    for t, n in texts.items():
        if t == name and clickable_ancestor(n) is not None:
            return True
    return False

cells = []
slots = []
for n in pkg_nodes:
    d = attrs(n).get("content-desc", "")
    c = center(n)
    if not c:
        continue
    m = re.match(r"(?:Anchor )?[Cc]ell (\d+), (\d+): (.+)$", d)
    if m:
        # The preview/cursor anchor cell gets the "Anchor cell r, c: ..."
        # form, and a blocked anchor ("empty, blocked") must not be a
        # tap target: classify it separately.
        detail = m.group(3)
        if "blocked" in detail:
            state = "blocked"
        elif "line" in detail:
            # Anchor whose placement completes at least one line (a
            # cross): the candidate-line marker joins the description.
            state = "anchor_line"
        elif "placeable" in detail:
            # Anchor (cursor) cell where the selected piece fits: a
            # non-destructive validity probe (T23 preview semantics).
            state = "anchor_ok"
        elif detail.startswith("empty"):
            state = "empty"
        else:
            state = "occupied"
        cells.append((int(m.group(1)), int(m.group(2)), c[0], c[1], state))
        continue
    m = re.match(r"(?:Selected, )?[Ss]lot ([ABC]): (.*)$", d)
    if m:
        idx = {"A": 0, "B": 1, "C": 2}[m.group(1)]
        detail = m.group(2).strip()
        empty = 1 if detail.startswith("empty") else 0
        selected = 1 if d.startswith("Selected") else 0
        # The piece description carries the catalog name, the box
        # dimensions and the occupancy pattern (T23 AC-4), e.g.
        # "dot, 1 by 1, pattern X" — the dot fast-path keys on it.
        name = dims = pattern = ""
        pm = re.match(r"(.+), (\d+) by (\d+), pattern (.+)$", detail)
        if pm:
            name = pm.group(1)
            dims = f"{pm.group(2)}x{pm.group(3)}"
            pattern = pm.group(4)
        slots.append((idx, c[0], c[1], empty, selected, name, dims, pattern))

cells.sort()
slots.sort()

# Screen classification (detail before map: the detail shows the map
# behind it; home before game: a game never shows Home buttons).
all_text = " ".join(texts.keys())
screen = "other"
if has_btn("Play") and "Best score" in all_text:
    screen = "detail"
elif has_btn("L01"):
    screen = "map"
elif has_btn("Free") or (has_btn("Continue") and has_btn("New game")):
    screen = "home"
elif cells:
    screen = "game"

print(f"SCREEN={screen}")
for t in ("Turn", "Points", "Streak"):
    m = re.search(t + r": (\d+)", all_text)
    if m:
        print(f"{t.upper()}={m.group(1)}")

NEEDLES = {
    "game_over": "Game over",
    "another_game": "Another game",
    "retry": "Retry",
    "play": "Play",
    "continue": "Continue",
    "new_game": "New game",
    "free": "Free",
    "adventure": "Adventure",
    "daily": "Daily",
    "discard": "Discard and start",
    "challenge": "Challenge:",
}
for key, needle in NEEDLES.items():
    print(f"HAS={key}={1 if needle in all_text else 0}")

m = re.search(r"Cursor at row (\d+), column (\d+)", all_text)
if m:
    print(f"CURSOR={m.group(1)}|{m.group(2)}")

for t, n in sorted(texts.items()):
    ca = clickable_ancestor(n)
    if ca is not None:
        c = center(ca)
        if c:
            print(f"BTN={t}|{c[0]}|{c[1]}")

for r, c, cx, cy, state in cells:
    print(f"CELL={r}|{c}|{cx}|{cy}|{state}")
for i, cx, cy, empty, selected, name, dims, pattern in slots:
    print(f"SLOT={i}|{cx}|{cy}|{empty}|{selected}|{name}|{dims}|{pattern}")
'

ui_q() { PKG="$PKG" python3 -c "$PY_PARSER" "$UI_XML" 2>>"$RUN_LOG" || true; }

UI_CACHE="SCREEN=dumpfailed"
refresh_ui() {
    dump_ui || return 1
    UI_CACHE="$(ui_q)"
    return 0
}
ui() { printf '%s\n' "$UI_CACHE"; }

screen_of() { ui | sed -n 's/^SCREEN=//p' | head -1; }
has() { ui | grep -qx "HAS=$1=1"; }
val_of() { ui | sed -n "s/^$1=//p" | head -1; }

cells_stream() { ui | grep "^CELL=" | sed 's/^CELL=//' || true; }
slots_stream() { ui | grep "^SLOT=" | sed 's/^SLOT=//' || true; }

cell_xy() { # $1=row $2=column -> "cx cy"
    cells_stream | awk -F'|' -v r="$1" -v c="$2" '$1==r && $2==c {print $3" "$4; exit}'
}
empty_cells() { cells_stream | awk -F'|' '$5=="empty" || $5=="anchor_ok" || $5=="anchor_line" {print $3" "$4}'; }
dot_slot() { # tray index holding the dot piece (1x1), empty when none
    slots_stream | awk -F'|' '$4==0 && $6=="dot" && $7=="1x1" {print $1; exit}' || true
}
occupied_count() { # board cells occupied (the cross-hunt gate keys on it)
    cells_stream | awk -F'|' '$5=="occupied"' | wc -l | tr -d ' '
}
btn_xy() { # $1 = exact button text -> "cx cy"
    ui | grep "^BTN=" | sed 's/^BTN=//' \
        | awk -F'|' -v t="$1" '$1==t {print $2" "$3; exit}' || true
}

tap_xy() { # "cx cy"
    [ -n "$1" ] || return 1
    # shellcheck disable=SC2086
    sh_dev input tap $1 >/dev/null 2>&1 || true
}
tap_btn() {
    local xy
    xy="$(btn_xy "$1")"
    [ -n "$xy" ] || { log "  (button '$1' not on screen)"; return 1; }
    tap_xy "$xy"
}

wait_screen() { # $1 = expected screen, $2 = timeout seconds, rest = HAS needles
    local want="$1" budget="$2"; shift 2
    local deadline=$((SECONDS + budget))
    while [ "$SECONDS" -lt "$deadline" ]; do
        refresh_ui || { sleep 0.5; continue; }
        if [ "$(screen_of)" = "$want" ]; then
            local ok=1 needle
            for needle in "$@"; do
                has "$needle" || ok=0
            done
            [ "$ok" = "1" ] && return 0
        fi
        sleep 0.7
    done
    log "  (timeout waiting for screen '$want')"
    return 1
}

# ------------------------------------------------------- game actions ---

PLACEMENTS=0
DRAGS=0
RESTARTS=0
PAUSES=0
MODE_CHANGES=0
MAX_STREAK=0
MAX_POINTS=0
SCAN_OFFSET=0
CYCLES=0
CROSS_HUNT=1   # hunt until the journey records its first line completion
A_START=0
A_TASK_AFTER_RESTARTS=""

note_stats() {
    local s p
    s="$(val_of STREAK || true)"; p="$(val_of POINTS || true)"
    if [ -n "$s" ] && [ "$s" -gt "$MAX_STREAK" ] 2>/dev/null; then MAX_STREAK="$s"; fi
    if [ -n "$p" ] && [ "$p" -gt "$MAX_POINTS" ] 2>/dev/null; then MAX_POINTS="$p"; fi
    return 0
}

select_slot() { # taps the first non-selected non-empty slot; echoes index
    local line idx xy
    # Tapping the already-selected slot toggles it OFF (T23 AC-5), so
    # prefer a non-empty slot that is not selected; when the only
    # non-empty slot is the selected one, keep the selection untouched.
    line="$(slots_stream | awk -F'|' '$4==0 && $5==0 {print $0; exit}')"
    if [ -z "$line" ]; then
        line="$(slots_stream | awk -F'|' '$4==0 {print $0; exit}')"
        [ -n "$line" ] || return 1
        idx="$(printf '%s' "$line" | cut -d'|' -f1)"
        printf '%s' "$idx"
        return 0
    fi
    idx="$(printf '%s' "$line" | cut -d'|' -f1)"
    xy="$(printf '%s' "$line" | cut -d'|' -f2,3 | tr '|' ' ')"
    tap_xy "$xy"
    printf '%s' "$idx"
}

# Local-fit placement: the engine accepts a tapped cell as the placement
# anchor (GameScreen onCellTap -> Anchor(row, column), validated by the
# pure inspect: every shape cell in-board and empty). So instead of
# blind-tapping empty cells and waiting for rejections, compute a valid
# anchor here from the cached board occupancy plus the selected piece
# pattern, and tap it directly — one dump + one tap per placement.
fit_anchor_xy() { # $1 = pattern (e.g. "X./XX") -> "cx cy" of a valid anchor, empty if none
    local pattern="$1"
    cells_stream | awk -F'|' -v pat="$pattern" -v off="$SCAN_OFFSET" '
        BEGIN {
            nrows = split(pat, rows, "/")
            n = 0; maxdr = 0; maxdc = 0
            for (i = 1; i <= nrows; i++) {
                for (j = 1; j <= length(rows[i]); j++) {
                    if (substr(rows[i], j, 1) == "X") {
                        n++; dr[n] = i - 1; dc[n] = j - 1
                        if (i - 1 > maxdr) maxdr = i - 1
                        if (j - 1 > maxdc) maxdc = j - 1
                    }
                }
            }
        }
        $5 == "occupied" { occ[$1 "|" $2] = 1 }
        { xy[$1 "|" $2] = $3 " " $4 }
        END {
            k = 0
            for (r = 0; r <= 7 - maxdr; r++)
                for (c = 0; c <= 7 - maxdc; c++) {
                    ok = 1
                    for (i = 1; i <= n; i++)
                        if (((r + dr[i]) "|" (c + dc[i])) in occ) { ok = 0; break }
                    if (ok) anchors[++k] = r "|" c
                }
            if (k == 0) { print ""; exit }
            idx = (off % k) + 1
            split(anchors[idx], a, "|")
            print xy[a[1] "|" a[2]]
        }' || true
}

place_fit() { # compute a valid anchor for the selected piece and tap it; 0 if accepted
    local turn0 selected0 pattern xy turn1
    turn0="$(val_of TURN || true)"
    selected0="$(slots_stream | awk -F'|' '$5==1 {print $1; exit}')"
    if [ -z "$selected0" ]; then
        selected0="$(select_slot)" || return 1
        [ -n "$selected0" ] || return 1
        refresh_ui || return 1   # the board shifts up on selection
    fi
    pattern="$(slots_stream | awk -F'|' -v i="$selected0" '$1==i {print $8; exit}')"
    [ -n "$pattern" ] || return 1
    xy="$(fit_anchor_xy "$pattern")"
    [ -n "$xy" ] || return 1
    tap_xy "$xy"
    sleep 0.5
    refresh_ui || true
    note_stats
    turn1="$(val_of TURN || true)"
    if [ -n "$turn0" ] && [ -n "$turn1" ] && [ "$turn1" -gt "$turn0" ]; then
        PLACEMENTS=$((PLACEMENTS + 1))
        SCAN_OFFSET=$(( (SCAN_OFFSET + 1) % 64 ))   # spread anchors: fragment the board, reach game over sooner
        return 0
    fi
    SCAN_OFFSET=$(( (SCAN_OFFSET + 5) % 64 ))
    return 1
}

place_once() { # tap a slot then scan-tap empty cells; 0 if the turn advanced
    local turn0 slot selected0 count tried xy turn1 dotidx slot_xy
    turn0="$(val_of TURN || true)"
    # Dot fast-path (endgame accelerator): the dot piece (catalog id 0,
    # 1x1) fits any empty cell, so the blind tap is guaranteed — no
    # sweep needed while the board still has gaps.
    dotidx="$(dot_slot)"
    if [ -n "$dotidx" ]; then
        selected0="$(slots_stream | awk -F'|' '$5==1 {print $1; exit}')"
        if [ "$selected0" != "$dotidx" ]; then
            slot_xy="$(slots_stream | awk -F'|' -v i="$dotidx" '$1==i {print $2" "$3; exit}')"
            [ -n "$slot_xy" ] || return 1
            tap_xy "$slot_xy"
            sleep 0.4
            refresh_ui || return 1   # the board shifts up on selection
        fi
        xy="$(empty_cells | head -1)"
        [ -n "$xy" ] || return 1
        tap_xy "$xy"
        sleep 0.5
        refresh_ui || true
        note_stats
        turn1="$(val_of TURN || true)"
        if [ -n "$turn0" ] && [ -n "$turn1" ] && [ "$turn1" -gt "$turn0" ]; then
            PLACEMENTS=$((PLACEMENTS + 1))
            return 0
        fi
        return 1
    fi
    # A rejection keeps the selection (T09 point 1): when a piece is
    # already selected, the cached geometry is current, so skip the
    # selection tap (it would toggle the selection OFF) and the re-dump.
    selected0="$(slots_stream | awk -F'|' '$5==1 {print $1; exit}')"
    if [ -n "$selected0" ]; then
        slot="$selected0"
    else
        slot="$(select_slot)" || return 1
        # Selecting a slot activates the T23 cursor controls, which shift
        # the board up (~240px at 1080x2340): re-dump so the cell
        # coordinates match the selected state, otherwise taps land on
        # the pre-selection geometry and get rejected.
        refresh_ui || return 1
    fi
    count="$(empty_cells | wc -l | tr -d ' ')"
    [ "$count" -gt 0 ] 2>/dev/null || return 1
    tried=0
    while [ "$tried" -lt 8 ]; do
        # Fixed row-major scan with a failure-driven rotation: dense row
        # packing completes horizontal lines (crosses) and keeps the
        # board filling toward game over; a rejected cycle shifts the
        # window so the retry does not repeat the same anchors.
        xy="$(empty_cells | awk -v n="$count" -v off="$SCAN_OFFSET" -v t="$tried" \
            'NR == (off + t) % n + 1 {print; exit}')"
        [ -n "$xy" ] || break
        tap_xy "$xy"
        tried=$((tried + 1))
        sleep 0.18
    done
    sleep 0.5
    refresh_ui || true
    note_stats
    turn1="$(val_of TURN || true)"
    if [ -n "$turn0" ] && [ -n "$turn1" ] && [ "$turn1" -gt "$turn0" ]; then
        PLACEMENTS=$((PLACEMENTS + 1))
        SCAN_OFFSET=0
        return 0
    fi
    SCAN_OFFSET=$(( (SCAN_OFFSET + 5) % 64 ))
    return 1
}

drag_once() { # a piece-selected swipe across the board (release submits)
    local a b selected0
    selected0="$(slots_stream | awk -F'|' '$5==1 {print $1; exit}')"
    if [ -z "$selected0" ]; then
        select_slot >/dev/null || return 1
        # Same board-shift reason as place_once: refresh before reading
        # the cell geometry.
        refresh_ui || return 1
    fi
    a="$(cell_xy 0 0)"
    b="$(cell_xy 7 7)"
    [ -n "$a" ] && [ -n "$b" ] || return 1
    # shellcheck disable=SC2086
    sh_dev input swipe $a $b 2500 >/dev/null 2>&1 || true
    DRAGS=$((DRAGS + 1))
    sleep 0.8
    refresh_ui || true
    note_stats
}

anchor_ok_xy() { # xy of a placeable cursor anchor (line-completing included)
    cells_stream | awk -F'|' '$5=="anchor_ok" || $5=="anchor_line" {print $3" "$4; exit}' || true
}
anchor_line_xy() { # xy of a cursor anchor that completes at least one line
    cells_stream | awk -F'|' '$5=="anchor_line" {print $3" "$4; exit}' || true
}

place_cursor() { # $1 = "cross" to hunt a line-completing anchor; else place
    local mode="${1:-}" turn0 selected0 turn1 found
    local max_phases=10
    if [ "$mode" = "cross" ]; then max_phases=4; fi   # the hunt is bounded hard
    turn0="$(val_of TURN || true)"
    selected0="$(slots_stream | awk -F'|' '$5==1 {print $1; exit}')"
    if [ -z "$selected0" ]; then
        select_slot >/dev/null || return 1
        refresh_ui || true
    fi
    # Probe the anchor cell (the cursor): "placeable" -> confirm with ✓.
    # "blocked" -> deterministic boustrophedon sweep in phases of seven
    # moves plus one probe (each dump costs ~2s on the emulator, so the
    # cursor steps are batched): →×7, ↓, ←×7, ↓, … covers every anchor
    # with one dump per phase and a bounded number of phases.
    local phase=0 s
    while [ "$phase" -lt "$max_phases" ]; do
        refresh_ui || return 1
        # Hunt mode confirms only on a line-completing anchor; place
        # mode confirms on any placeable one.
        if [ "$mode" = "cross" ]; then found="$(anchor_line_xy)"
        else found="$(anchor_ok_xy)"; fi
        if [ -n "$found" ]; then
            tap_btn "✓" || return 1
            sleep 0.5
            refresh_ui || true
            note_stats
            turn1="$(val_of TURN || true)"
            if [ -n "$turn0" ] && [ -n "$turn1" ] && [ "$turn1" -gt "$turn0" ]; then
                PLACEMENTS=$((PLACEMENTS + 1))
                return 0
            fi
            return 1
        fi
        for s in 1 2 3 4 5 6 7; do
            if [ $((phase % 2)) -eq 0 ]; then tap_btn "→" || true
            else tap_btn "←" || true; fi
            sleep 0.12
        done
        tap_btn "↓" || true
        sleep 0.12
        phase=$((phase + 1))
    done
    return 1
}

rotate_slot() { # select a different non-empty slot; 0 when a switch happened
    # The engine only ends the game when NO tray piece fits, so when
    # every strategy refuses the selected piece the journey must try
    # the other slots instead of spinning on an unplaceable one
    # (observed: the chair refused everywhere while the trioH fitted).
    local cur cand xy
    cur="$(slots_stream | awk -F'|' '$5==1 {print $1; exit}')"
    cand="$(slots_stream | awk -F'|' -v c="$cur" '$4==0 && $1!=c {print $1"|"$2"|"$3; exit}')"
    [ -n "$cand" ] || return 1
    xy="$(printf '%s' "$cand" | cut -d'|' -f2,3 | tr '|' ' ')"
    tap_xy "$xy"
    sleep 0.4
    refresh_ui || true   # the board shifts on selection (T23 cursor)
    return 0
}

in_terminal_panel() { has game_over || has another_game || has retry; }

play_cycle() { # one placement or drag inside a playing game screen
    if in_terminal_panel; then return 2; fi
    CYCLES=$((CYCLES + 1))
    # Cross hunt: until the journey records its first line completion,
    # one cycle in four probes for a line-completing anchor (the engine
    # marks it "line" on the anchor description) — but only once the
    # board is dense enough for lines to be near completion. The sweep
    # is bounded (4 phases), so a failed hunt never stalls the journey.
    if [ "$CROSS_HUNT" = "1" ] && [ $((CYCLES % 4)) -eq 1 ] \
        && [ "$(occupied_count)" -ge 20 ]; then
        if place_cursor cross; then
            CROSS_HUNT=0
            log "  cross landed (streak=$(val_of STREAK)) — hunt retired"
            return 0
        fi
    fi
    if [ $(( (PLACEMENTS + DRAGS) % 4 )) -eq 3 ]; then
        drag_once || place_cursor || true
    else
        # Local-fit placement first (one dump + one accepted tap); the
        # blind scan and the cursor probe (T23) are the fallbacks. When
        # every strategy refuses the selected piece, rotate the
        # selection to another non-empty slot and retry once: the tray
        # may still hold a placeable piece (the engine ends the game
        # only when NO piece fits).
        if place_fit || place_once || place_cursor; then
            :
        else
            rotate_slot && { place_fit || place_once || place_cursor || true; }
        fi
    fi
    return 0
}

game_over_handle() { # restart the finished session while the budget allows
    [ "$RESTARTS" -lt 5 ] || return 1
    if has another_game; then
        tap_btn "Another game" || return 1
    elif has retry; then
        tap_btn "Retry" || return 1
    else
        return 1
    fi
    RESTARTS=$((RESTARTS + 1))
    log "  restart #$RESTARTS"
    wait_screen game 20 || true
    refresh_ui || true
    note_stats
    return 0
}

play_until_gameover() { # play the current session until it ends (cap 900s)
    local deadline=$((SECONDS + 900))
    while [ "$SECONDS" -lt "$deadline" ]; do
        refresh_ui || { sleep 0.5; continue; }
        case "$(screen_of)" in
            game)
                if in_terminal_panel; then
                    # A restart button spends the budget; without one
                    # (e.g. a campaign win panel) escape to Home so the
                    # caller can start a fresh session instead of
                    # spinning on the same panel.
                    if game_over_handle; then :; else go_home || true; break; fi
                else
                    play_cycle || true
                fi
                ;;
            home) enter_free || true ;;
            launcher) launch_app || true ;;
            *) sleep 0.5 ;;
        esac
    done
    return 0
}

# ------------------------------------------------------ navigation ---

launch_app() {
    sh_dev am start -n "$MAIN_ACTIVITY" >>"$RUN_LOG" 2>&1 || true
    wait_screen home 20 || true
}

go_home() { # Back until Home; relaunch if the app exited to the launcher
    local i
    for i in 1 2 3 4; do
        refresh_ui || { sleep 0.5; continue; }
        case "$(screen_of)" in
            home) return 0 ;;
            launcher) launch_app; return 0 ;;
            *) sh_dev input keyevent KEYCODE_BACK >/dev/null 2>&1 || true; sleep 1 ;;
        esac
    done
    return 1
}

enter_free() { # Home -> a playing Free session (resume or fresh)
    go_home || return 1
    refresh_ui || true
    if has continue; then
        tap_btn "Continue" || true
        wait_screen game 20 && return 0
    fi
    if has new_game; then
        tap_btn "New game" || true
        sleep 1
        refresh_ui || true
        if has discard; then tap_btn "Discard and start" || true; fi
        wait_screen game 20 && return 0
    fi
    if has free; then
        tap_btn "Free" || true
        wait_screen game 20 && return 0
    fi
    return 1
}

ensure_restarts() { # spend the restart budget inside a total play budget
    local deadline=$((SECONDS + 1500))
    while [ "$RESTARTS" -lt 5 ] && [ "$SECONDS" -lt "$deadline" ]; do
        play_until_gameover || true
    done
    return 0
}

short_play_segment() { # play for $1 seconds inside a game screen
    local deadline=$((SECONDS + ${1:-30}))
    while [ "$SECONDS" -lt "$deadline" ]; do
        refresh_ui || { sleep 0.5; continue; }
        case "$(screen_of)" in
            game)
                if in_terminal_panel; then
                    game_over_handle || return 0
                else
                    play_cycle || true
                fi
                ;;
            home) enter_free || true ;;
            launcher) launch_app || true ;;
            *) sleep 0.5 ;;
        esac
    done
    return 0
}

pause_once() { # Back from a game screen pauses the session (P counter)
    refresh_ui || true
    if [ "$(screen_of)" != "game" ]; then
        # Back into a playing session first: Free resumes a saved
        # PLAYING session (startFree), so the pause always happens
        # inside a game.
        enter_free || true
        refresh_ui || true
    fi
    if [ "$(screen_of)" != "game" ]; then
        log "  (pause requested but no game screen reachable; skipping)"
        return 0
    fi
    sh_dev input keyevent KEYCODE_BACK >/dev/null 2>&1 || true
    sleep 1.2
    PAUSES=$((PAUSES + 1))
    log "  pause #$PAUSES"
    go_home || true
}

resume_continue() {
    go_home || return 1
    refresh_ui || true
    if has continue; then
        tap_btn "Continue" || true
        wait_screen game 20 && return 0
    fi
    enter_free
}

mode_adventure() { # Adventure -> L01 -> play -> pause inside -> resume -> home
    go_home || return 1
    tap_btn "Adventure" || return 1
    wait_screen map 15 || return 1
    tap_btn "L01" || return 1
    wait_screen detail 15 || return 1
    tap_btn "Play" || return 1
    wait_screen game 20 || return 1
    MODE_CHANGES=$((MODE_CHANGES + 1))
    log "  mode change: Adventure (level L01)"
    place_once || true
    place_once || true
    # Pause inside the campaign session, then re-enter (T18 AC-7 resume).
    sh_dev input keyevent KEYCODE_BACK >/dev/null 2>&1 || true
    sleep 1.2
    PAUSES=$((PAUSES + 1))
    log "  pause #$PAUSES (campaign)"
    go_home || true
    tap_btn "Adventure" || true
    wait_screen map 15 || true
    tap_btn "L01" || true
    wait_screen detail 15 || true
    tap_btn "Play" || true
    wait_screen game 20 || true
    place_once || true
    sh_dev input keyevent KEYCODE_BACK >/dev/null 2>&1 || true
    sleep 1
    go_home || true
}

mode_daily() { # Daily -> play -> pause inside -> home
    go_home || return 1
    tap_btn "Daily" || return 1
    wait_screen game 20 challenge || return 1
    MODE_CHANGES=$((MODE_CHANGES + 1))
    log "  mode change: Daily"
    place_once || true
    place_once || true
    sh_dev input keyevent KEYCODE_BACK >/dev/null 2>&1 || true
    sleep 1.2
    PAUSES=$((PAUSES + 1))
    log "  pause #$PAUSES (daily)"
    go_home || true
}

# ------------------------------------------------------- measurements ---

activity_records() { # live ActivityRecords of the package (AC-2 method)
    # Only the Hist entries are the real back stack: the dumpsys output
    # also mentions historical ActivityRecord ids (previous launches,
    # orientation sources, ...). sz= of the task is the secondary signal.
    local dump n
    dump="$(sh_dev dumpsys activity activities 2>/dev/null || true)"
    n="$(printf '%s\n' "$dump" | grep -E "Hist.*ActivityRecord\{[^}]*$PKG" \
        | grep -o 'ActivityRecord{[^ }]*' | sort -u | wc -l | tr -d ' ' || true)"
    printf '%s\n' "${n:-0}"
}

task_size() { # sz= of the task of the package (0 when absent)
    local dump sz
    dump="$(sh_dev dumpsys activity activities 2>/dev/null || true)"
    sz="$(printf '%s\n' "$dump" | grep -o "Task{[^}]*A=[0-9]*:$PKG[^}]*sz=[0-9]*" \
        | grep -o 'sz=[0-9]*' | head -1 | cut -d= -f2 || true)"
    printf '%s\n' "${sz:-0}"
}

meminfo_snapshot() { # $1 = label; keeps the TOTAL Pss line
    local line
    line="$(sh_dev dumpsys meminfo "$PKG" 2>/dev/null | grep -E '^[[:space:]]*TOTAL' | head -1 || true)"
    log "MEM $1: $(printf '%s\n' "$line" | awk '{printf "%s %s %s %s", $1, $2, $3, $4}')"
    printf '%s\n' "$line" >> "$OUT_DIR/meminfo.log"
}

gfxinfo_reset() { sh_dev dumpsys gfxinfo "$PKG" reset >/dev/null 2>&1 || true; }

gfxinfo_capture() { # $1 = label
    local out
    out="$(sh_dev dumpsys gfxinfo "$PKG" 2>/dev/null || true)"
    printf '%s\n' "$out" > "$OUT_DIR/gfxinfo-$1.txt"
    log "GFXINFO[$1]:"
    printf '%s\n' "$out" \
        | grep -E "Total frames rendered|Janky frames:|percentile|Missed Vsync|High input latency|Slow UI thread|Frame deadline missed:" \
        | sed 's/^/  /' | tee -a "$RUN_LOG" || true
}

env_capture() {
    {
        echo "date_utc=$(date -u +%Y-%m-%dT%H:%M:%SZ)"
        echo "model=$MODEL"
        echo "build_type=$BUILD_TYPE"
        echo "api=$(sh_dev getprop ro.build.version.sdk | tr -d '\r')"
        echo "android_release=$(sh_dev getprop ro.build.version.release | tr -d '\r')"
        echo "display_id=$(sh_dev getprop ro.build.display.id | tr -d '\r')"
        echo "refresh_rate=$(sh_dev dumpsys display | grep -o 'renderFrameRate [0-9.]*' | head -1 | tr -d '\r')"
        echo "abi=$(sh_dev getprop ro.product.cpu.abi | tr -d '\r')"
        echo "gpu_egl=$(sh_dev getprop ro.hardware.egl | tr -d '\r')"
        echo "version_name=$(sh_dev dumpsys package "$PKG" | grep -m1 'versionName=' | cut -d= -f2 | tr -d '\r')"
        echo "build_variant=release (isProfileable=true, isMinifyEnabled=false)"
        echo "save_access=$SAVE_ACCESS"
        echo "emulator_only=$EMULATOR_ONLY"
    } | tee -a "$RUN_LOG" > "$OUT_DIR/environment.txt"
}

# ------------------------------------------------------------- phase A ---

# Host epoch with milliseconds (macOS date lacks %N; python3 is a
# declared prerequisite of this script).
now_s() { python3 -c 'import time; print("%.3f" % time.time())'; }

phase_a_drag_io() {
    log "== Phase A: drag I/O verification (no disk write / no hasMove while moving)"
    enter_free || { log "  (could not enter a Free game; phase A skipped)"; return 0; }
    A_START="$(activity_records)"
    log "ActivityRecords after the first entry: $A_START (task sz=$(task_size))"
    meminfo_snapshot "after-first-entry"
    # One accepted placement creates the save document.
    place_once || true
    refresh_ui || true

    if [ "$SAVE_ACCESS" = "none" ]; then
        log "  save-file invariance: SKIPPED (no private-dir access)"
        return 0
    fi

    # Settle first: the accepted placement's write is asynchronous. A
    # pending write landing inside the movement window would pollute
    # the verdict through no fault of the drag path, so wait until two
    # consecutive hashes agree (bounded) and use that quiescent state
    # as the baseline.
    local h_settle h_prev settle=0
    h_prev="$(save_hash)"
    while [ "$settle" -lt 10 ]; do
        sleep 0.5
        h_settle="$(save_hash)"
        [ "$h_settle" = "$h_prev" ] && break
        h_prev="$h_settle"
        settle=$((settle + 1))
    done
    local h0 s0
    h0="$h_prev"; s0="$(save_stat)"
    log "  save before drags (settled): hash=$h0 stat=$s0"

    # Select a piece, then move the finger across the board for 8s.
    # A background sampler hashes the save every ~0.5s while the finger
    # moves. No UI dump runs during the gesture: a mid-swipe dump fails
    # while the input pipeline is busy and has been observed to cut the
    # injected gesture short — an early release would submit a
    # legitimate write inside the movement window and pollute the
    # verdict. The invariance evidence is the hash window plus the
    # post-release turn reading instead.
    select_slot >/dev/null || { log "  (no piece selected; phase A skipped)"; return 0; }
    # Refresh after the selection: the cursor controls shift the board
    # (see place_once), so the swipe endpoints must come from the
    # selected-state geometry.
    refresh_ui || { log "  (dump failed after selection; phase A skipped)"; return 0; }
    local a b
    a="$(cell_xy 0 0)"
    b="$(cell_xy 7 7)"
    [ -n "$a" ] && [ -n "$b" ] || { log "  (board cells not found; phase A skipped)"; return 0; }

    local turn0 t_cmd t_end
    turn0="$(val_of TURN || true)"
    : > "$OUT_DIR/drag-samples.log"
    t_cmd="$(now_s)"
    # shellcheck disable=SC2086
    sh_dev input swipe $a $b 8000 >/dev/null 2>&1 &
    local swipe_pid=$!
    sleep 0.4
    local i
    for i in $(seq 1 19); do
        printf '%s %s\n' "$(now_s)" "$(save_hash)" >> "$OUT_DIR/drag-samples.log"
        sleep 0.35
    done
    wait "$swipe_pid" 2>/dev/null || true
    t_end="$(now_s)"
    # Let the release write (expected — the release submits the move)
    # land and settle, then record the post-release state.
    sleep 1
    local h_after s_after hp
    hp="$(save_hash)"
    settle=0
    while [ "$settle" -lt 10 ]; do
        sleep 0.5
        h_after="$(save_hash)"
        [ "$h_after" = "$hp" ] && break
        hp="$h_after"
        settle=$((settle + 1))
    done
    s_after="$(save_stat)"
    DRAGS=$((DRAGS + 1))
    refresh_ui || true
    note_stats
    local turn_after
    turn_after="$(val_of TURN || true)"

    # Classify the samples against the gesture geometry, not the
    # post-wait clock: the swipe lasts 8000 ms and the release (the
    # expected write) cannot precede t_cmd + 8.0 (adb overhead only
    # delays it). Samples strictly before t_cmd + 7.5 are therefore
    # "during movement" with a 0.5 s safety margin; anything later
    # belongs to the release window. t_end (recorded after wait, ~1 s
    # late) is kept for the log only.
    local verdict_in
    verdict_in="$(awk -v t_move="$t_cmd" -v h0="$h0" '
        BEGIN { cutoff = t_move + 7.5 }
        ($1 + 0) < cutoff {
            n++
            if ($2 != h0) changed++
        }
        END {
            if (n == 0) print "NO_SAMPLES"
            else if (changed > 0) print "CHANGED " changed "/" n
            else print "STABLE " n
        }' "$OUT_DIR/drag-samples.log")"
    log "  swipe window: $(awk -v a="$t_cmd" -v b="$t_end" 'BEGIN {printf "%.1f", b - a}')s (command start to gesture end, incl. adb overhead)"
    log "  movement cutoff: t_cmd+7.5s (the 8s release cannot precede t_cmd+8.0s)"
    log "  save during finger movement: $verdict_in (samples before the release)"
    log "  save after release:          hash=$h_after stat=$s_after"
    case "$verdict_in" in
        STABLE*)
            log "  VERDICT: no disk write during finger movement (hash stable in every in-window sample)"
            log "  VERDICT: no accepted move while the finger moved (the save"
            log "           transaction enqueues synchronously on acceptance, so a"
            log "           move accepted mid-movement would write in-window); the"
            log "           drag path never runs hasMove (static call graph: the"
            log "           engine query is referenced only by app/save/"
            log "           SaveValidator.kt at load time)"
            echo "drag_io_disk_write_during_movement=NONE" >> "$SUMMARY"
            echo "drag_io_state_invariance=PASS" >> "$SUMMARY"
            ;;
        NO_SAMPLES*)
            log "  VERDICT: no samples inside the movement window — inconclusive"
            echo "drag_io_disk_write_during_movement=INCONCLUSIVE" >> "$SUMMARY"
            ;;
        *)
            log "  VERDICT: UNEXPECTED write during finger movement — investigate"
            echo "drag_io_disk_write_during_movement=UNEXPECTED" >> "$SUMMARY"
            ;;
    esac
    # The only expected state change is the release submission: the
    # turn advances when the release anchor was accepted, and the
    # post-release hash change records that write.
    if [ -n "$turn0" ] && [ -n "$turn_after" ]; then
        log "  TURN before=$turn0 after-release=$turn_after (the release submission is the only expected state change)"
        if [ "$turn_after" -gt "$turn0" ] 2>/dev/null; then
            echo "drag_io_release_submitted=YES" >> "$SUMMARY"
        else
            echo "drag_io_release_submitted=NO (anchor refused; no write expected)" >> "$SUMMARY"
        fi
    fi
    meminfo_snapshot "after-phase-a"
}

# ------------------------------------------------------------- phase B ---

phase_b_journey() {
    log "== Phase B: journey schedule (drags, crosses, mode changes, 10 pauses, 5 restarts)"
    local t_start=$SECONDS

    # The long play segment earns the five restarts internally
    # (game_over_handle loops while RESTARTS<5), with the drags and the
    # bounded cross hunt on the way. ensure_restarts bounds the total
    # play time even if a session outlives its cap.
    ensure_restarts                                      # -> restarts #1-#5
    activity_records > "$OUT_DIR/activity-after-restarts.txt" || true
    A_TASK_AFTER_RESTARTS="$(task_size)"
    meminfo_snapshot "after-restarts"

    pause_once                                           # pause #1
    resume_continue || true
    if [ "$RESTARTS" -lt 5 ]; then
        ensure_restarts                                 # make-up if cut short
    else
        short_play_segment 45                           # keep a game alive
    fi
    pause_once                                           # pause #2
    resume_continue || true
    short_play_segment 30
    mode_adventure || true                              # mode change + pause #3
    enter_free || true
    mode_daily || true                                  # mode change + pause #4
    enter_free || true
    # Pauses #5-#10 inside free sessions, with short play between.
    local i
    for i in 5 6 7 8 9 10; do
        short_play_segment 30 || true
        pause_once
        resume_continue || true
    done
    activity_records >> "$OUT_DIR/activity-after-restarts.txt" || true
    meminfo_snapshot "after-restarts-2"

    log "  journey wall time: $((SECONDS - t_start))s"
    echo "journey_wall_seconds=$((SECONDS - t_start))" >> "$SUMMARY"
}

# ------------------------------------------------------------- phase C ---

phase_c_capture() {
    log "== Phase C: capture"
    gfxinfo_capture journey
    meminfo_snapshot journey-end
    local a_end
    a_end="$(activity_records)"
    log "ActivityRecords for $PKG at the end: $a_end"
    echo "activity_records_start=$A_START" >> "$SUMMARY"
    echo "task_size_start=$(task_size)" >> "$SUMMARY"
    # Captured right after the restarts in phase B (not at the end).
    echo "task_size_after_restarts=${A_TASK_AFTER_RESTARTS:-n/a}" >> "$SUMMARY"
    echo "activity_records_after_restarts=$(tail -1 "$OUT_DIR/activity-after-restarts.txt" 2>/dev/null || echo n/a)" >> "$SUMMARY"
    echo "activity_records_end=$a_end" >> "$SUMMARY"
    echo "placements=$PLACEMENTS" >> "$SUMMARY"
    echo "drags=$DRAGS" >> "$SUMMARY"
    echo "restarts=$RESTARTS" >> "$SUMMARY"
    echo "pauses=$PAUSES" >> "$SUMMARY"
    echo "mode_changes=$MODE_CHANGES" >> "$SUMMARY"
    echo "max_streak=$MAX_STREAK" >> "$SUMMARY"
    echo "max_points=$MAX_POINTS" >> "$SUMMARY"
    # A line completion is proved by the streak: the engine only
    # increments it on a move that clears at least one line
    # (docs/RULES.md step 3). The dedicated cursor hunt is one way to
    # land a cross, but the dense row packing can complete lines too;
    # the flag reports whether any cross happened, not only the hunt.
    if [ "$CROSS_HUNT" = "0" ] || [ "$MAX_STREAK" -ge 1 ] 2>/dev/null; then
        echo "cross_landed=YES" >> "$SUMMARY"
    else
        echo "cross_landed=NO" >> "$SUMMARY"
    fi
    if [ "$PAUSES" -lt 10 ] || [ "$RESTARTS" -lt 5 ] || [ "$MODE_CHANGES" -lt 2 ]; then
        echo "schedule_complete=PARTIAL (pauses=$PAUSES/10 restarts=$RESTARTS/5 mode_changes=$MODE_CHANGES/2)" >> "$SUMMARY"
    else
        echo "schedule_complete=FULL" >> "$SUMMARY"
    fi
    env_capture
    sh_dev force-stop "$PKG" >/dev/null 2>&1 || true
}

# --------------------------------------------------------------- main ---

log "== T27 performance run — device: $MODEL ($BUILD_TYPE), out: $OUT_DIR"
env_capture
# Launch first so the journey-start snapshot has a live process to
# measure (a pre-launch dumpsys meminfo has no TOTAL line).
launch_app || true
meminfo_snapshot journey-start
gfxinfo_reset

phase_a_drag_io
phase_b_journey
phase_c_capture

log "== Run finished. Raw logs: $OUT_DIR"
log "   Summary: $SUMMARY"