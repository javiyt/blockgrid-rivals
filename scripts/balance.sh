#!/usr/bin/env bash
# Opt-in balance sweep of T26 (docs/tasks/T26.md, issue #26).
#
# Runs the extensive 500-seed simulation (`:engine:balanceSimulation`,
# engine/build.gradle.kts) TWICE and compares the data bodies, so a
# change in the simulator or in the strategies shows up as a diff
# (acceptance criterion 2: byte-identical data across runs). The sweep
# itself is deterministic (fixed seeds, integer-only geometry, no clock,
# no floating point in the data); the only non-deterministic part of this
# script is the header (date, revision, duration), which is kept OUTSIDE
# the compared region.
#
# The sweep is NOT part of the push/PR verification: `:engine:test` and
# scripts/check.sh never run it (see the structural test in
# BalanceSimulationTest). It needs only a JDK, not the Android SDK.
#
# Usage: scripts/balance.sh
# Output: the data body is printed to stdout; the two full Gradle runs
# and the extracted bodies are kept under a temporary directory whose
# path is printed at the end (delete it when you are done).
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$REPO_ROOT"

RUN_DIR="$(mktemp -d "${TMPDIR:-/tmp}/blockgrid-balance.XXXXXX")"

run_once() {
  local n="$1"
  local start end
  start="$(date +%s)"
  echo "run $n: $(date -u +%Y-%m-%dT%H:%M:%SZ) revision $(git rev-parse HEAD 2>/dev/null || echo unknown)" >&2
  ./gradlew --no-daemon :engine:balanceSimulation >"$RUN_DIR/run$n.out" 2>&1
  end="$(date +%s)"
  echo "run $n: duration $((end - start))s" >&2
  # Extract only the data body (between the markers printed by
  # BalanceSimulationMain); everything else (Gradle logs, timings) is
  # non-deterministic and must not be compared.
  sed -n '/BEGIN_BALANCE_DATA/,/END_BALANCE_DATA/p' "$RUN_DIR/run$n.out" \
    >"$RUN_DIR/body$n.txt"
}

run_once 1
run_once 2

if diff -u "$RUN_DIR/body1.txt" "$RUN_DIR/body2.txt" >"$RUN_DIR/diff.txt"; then
  echo "DETERMINISM: PASS (two runs produced byte-identical data bodies)" >&2
else
  echo "DETERMINISM: FAIL (the data bodies differ; see the diff above)" >&2
  cat "$RUN_DIR/diff.txt" >&2
  exit 1
fi

cat "$RUN_DIR/body1.txt"
echo >&2
echo "full runs and bodies kept under: $RUN_DIR" >&2