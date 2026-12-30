package dev.javiyt.blockgridrivals.engine.balance

import dev.javiyt.blockgridrivals.engine.Anchor
import dev.javiyt.blockgridrivals.engine.Board
import dev.javiyt.blockgridrivals.engine.EndReason
import dev.javiyt.blockgridrivals.engine.GameMode
import dev.javiyt.blockgridrivals.engine.GamePhase
import dev.javiyt.blockgridrivals.engine.GameState
import dev.javiyt.blockgridrivals.engine.DealState
import dev.javiyt.blockgridrivals.engine.MoveOracle
import dev.javiyt.blockgridrivals.engine.PlayAction
import dev.javiyt.blockgridrivals.engine.PlayResult
import dev.javiyt.blockgridrivals.engine.PieceId
import dev.javiyt.blockgridrivals.engine.Placement
import dev.javiyt.blockgridrivals.engine.ShapeCatalog
import dev.javiyt.blockgridrivals.engine.TestFixtures
import dev.javiyt.blockgridrivals.engine.TraceStep
import dev.javiyt.blockgridrivals.engine.campaign.CampaignLevel
import dev.javiyt.blockgridrivals.engine.newGame
import dev.javiyt.blockgridrivals.engine.place
import dev.javiyt.blockgridrivals.engine.play
import dev.javiyt.blockgridrivals.engine.resolve
import dev.javiyt.blockgridrivals.engine.resultState
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Fast regression tests of the T26 balance measurement
 * (docs/tasks/T26.md, issue #26), at a small scale so `:engine:test`
 * stays in seconds on every push (the extensive 500-seed sweep is the
 * opt-in `balanceSimulation` task, out of scope for CI).
 *
 * Coverage map (plan of the issue):
 * - AC-1: the per-strategy count invariant `terminal + truncated =
 *   games` and the terminal/truncated classification at the limit
 *   boundary (a low limit forces truncation; a blocked session is
 *   terminal).
 * - AC-2: determinism — two runs of `simulateFree`/`simulateCampaign`
 *   are identical; the recorded strategies replay through
 *   [dev.javiyt.blockgridrivals.engine.SeededPlayer.replay].
 * - Tie order: slot A → B → C, then row, then column, for both
 *   strategies, on artificial states.
 * - Immediate score: the strategy geometry is contrasted against the
 *   engine formula (`n + 12 * L^2 + 4 * (streak - 1)`, docs/RULES.md
 *   step 3) with `place`/`resolve` as the independent authority, and
 *   against [MoveOracle] for the feasibility of the chosen move.
 * - Percentiles: nearest-rank with exact integer arithmetic.
 * - Adventure: deterministic on a fixture level and on the real
 *   `content/campaign.json` through `parseCampaign`.
 * - Out-of-scope guard: the extensive sweep is registered but never
 *   wired to the verification tasks.
 */
class BalanceSimulationTest {

    // ----------------------------------------------------------------
    // AC-2: determinism and replay consistency.
    // ----------------------------------------------------------------

    @Test
    fun `simulateFree is deterministic and agrees with a seeded replay`() {
        for (seed in 0L..9L) {
            for (strategy in BalanceStrategy.entries) {
                val first = simulateFree(seed, strategy, SMALL_LIMIT)
                val second = simulateFree(seed, strategy, SMALL_LIMIT)
                assertEquals("seed $seed $strategy: two runs must be identical", first, second)

                // The actions the strategy plays, replayed through the
                // documented replay contract, reach the same result.
                val actions = derivedActions(newGame(seed), strategy, SMALL_LIMIT)
                val replayed = dev.javiyt.blockgridrivals.engine.SeededPlayer.replay(seed, actions)
                assertTrue("seed $seed $strategy: replay must accept every action",
                    replayed.all { it is PlayResult.Accepted })
                val final = replayed.last().resultState()
                assertEquals("seed $seed $strategy: replayed turns", first.turns, final.turn)
                assertEquals("seed $seed $strategy: replayed points", first.points, final.points)
                assertEquals("seed $seed $strategy: replayed phase",
                    if (first.terminal) GamePhase.LOST else GamePhase.PLAYING, final.phase)
                assertEquals("seed $seed $strategy: replayed end reason", first.endReason, final.endReason)
            }
        }
    }

    @Test
    fun `simulateFree results are not all identical across seeds`() {
        // Guard against a degenerate simulator that returns the same
        // result for every seed (the sweep data must vary).
        val results = (0L..9L).map { simulateFree(it, BalanceStrategy.FIRST_LEGAL_MOVE, SMALL_LIMIT) }
        assertTrue("expected varied results, got ${results.map { it.turns }}",
            results.map { it.turns }.toSet().size > 1)
    }

    // ----------------------------------------------------------------
    // AC-1: coverage invariant and terminal/truncated classification.
    // ----------------------------------------------------------------

    @Test
    fun `every game is classified exactly once as terminal or truncated`() {
        for (strategy in BalanceStrategy.entries) {
            val results = (0L..19L).map { simulateFree(it, strategy, SWEEP_LIMIT) }
            val terminal = results.count { it.terminal }
            val truncated = results.count { it.truncated }
            assertEquals("strategy $strategy: terminal + truncated must be 20",
                20, terminal + truncated)
            for (result in results) {
                assertNotEquals("a game cannot be both terminal and truncated",
                    result.terminal, result.truncated)
                if (result.terminal) {
                    assertEquals("Free terminal games end blocked", EndReason.BLOCKED, result.endReason)
                    assertTrue("terminal games end before the limit", result.turns < SWEEP_LIMIT)
                } else {
                    assertEquals("truncated games end at the limit", SWEEP_LIMIT.toLong(), result.turns)
                    assertEquals(EndReason.NONE, result.endReason)
                }
            }
        }
    }

    @Test
    fun `the limit boundary separates truncated from terminal`() {
        // Seed 111 with FIRST_LEGAL_MOVE is the shortest game of the
        // sweep: terminal at exactly 14 accepted turns. With a limit of
        // 13 the same session is truncated at 13 turns.
        val terminal = simulateFree(111L, BalanceStrategy.FIRST_LEGAL_MOVE, 14)
        assertTrue(terminal.terminal)
        assertEquals(14L, terminal.turns)
        assertEquals(56L, terminal.points)
        val truncated = simulateFree(111L, BalanceStrategy.FIRST_LEGAL_MOVE, 13)
        assertTrue(truncated.truncated)
        assertEquals(13L, truncated.turns)

        // Seed 299 with HIGHEST_IMMEDIATE_SCORE ends at exactly 22 turns.
        val highestTerminal = simulateFree(299L, BalanceStrategy.HIGHEST_IMMEDIATE_SCORE, 22)
        assertTrue(highestTerminal.terminal)
        assertEquals(22L, highestTerminal.turns)
        val highestTruncated = simulateFree(299L, BalanceStrategy.HIGHEST_IMMEDIATE_SCORE, 21)
        assertTrue(highestTruncated.truncated)
        assertEquals(21L, highestTruncated.turns)
    }

    @Test
    fun `a zero limit truncates without playing`() {
        val result = simulateFree(0L, BalanceStrategy.FIRST_LEGAL_MOVE, 0)
        assertTrue(result.truncated)
        assertEquals(0L, result.turns)
        assertEquals(0L, result.points)
    }

    // ----------------------------------------------------------------
    // Tie order: slot A -> B -> C, then row, then column.
    // ----------------------------------------------------------------

    @Test
    fun `ties break by slot then row then column`() {
        // Checkerboard: only the dot fits (every other shape needs two
        // adjacent cells of the same parity). With tray [bar, dot, dot]
        // the bar has no candidate, and the two dots tie on score, so
        // both strategies must pick slot B (1) at the first row-major
        // free cell (0, 1).
        val state = freeState(TestFixtures.checkerboard(), listOf(PieceId.of(10), PieceId.of(0), PieceId.of(0)))
        val expected = TraceStep(turn = 0L, slot = 1, anchor = Anchor(0, 1))
        assertEquals("FIRST_LEGAL tie order", expected, BalanceStrategy.FIRST_LEGAL_MOVE.nextStep(state))
        assertEquals("HIGHEST tie order", expected, BalanceStrategy.HIGHEST_IMMEDIATE_SCORE.nextStep(state))
    }

    @Test
    fun `highest score beats the first legal move when they differ`() {
        // Row 0 full except (0, 7): the trioH in slot A has no line
        // candidate (best 3 points at (1, 0)), while the dot in slot B
        // completes row 0 (1 + 12 = 13 points at (0, 7)). FIRST_LEGAL
        // takes the trioH; HIGHEST takes the dot.
        val board = TestFixtures.boardFromRows(
            listOf("XXXXXXX.", "........", "........", "........", "........", "........", "........", "........"),
        )
        val state = freeState(board, listOf(PieceId.of(3), PieceId.of(0), PieceId.of(0)))
        assertEquals(
            TraceStep(turn = 0L, slot = 0, anchor = Anchor(1, 0)),
            BalanceStrategy.FIRST_LEGAL_MOVE.nextStep(state),
        )
        assertEquals(
            TraceStep(turn = 0L, slot = 1, anchor = Anchor(0, 7)),
            BalanceStrategy.HIGHEST_IMMEDIATE_SCORE.nextStep(state),
        )
    }

    // ----------------------------------------------------------------
    // Immediate score against the engine formula and the geometry.
    // ----------------------------------------------------------------

    @Test
    fun `immediate score matches the engine formula for every candidate`() {
        for (streak in listOf(0, 2)) {
            val board = TestFixtures.boardFromRows(
                listOf("XXXXXXX.", "........", "........", "........", "........", "........", "........", "........"),
            )
            val state = freeState(board, listOf(PieceId.of(3), PieceId.of(0), PieceId.of(0)), streak = streak)
            val occupied = boardMask(state.board)
            var candidates = 0
            var best = Long.MIN_VALUE
            // Independent authority: the public place/resolve contract.
            for (slot in state.deal.tray.pieces.indices) {
                val piece = state.deal.tray.pieces[slot] ?: continue
                val shape = ShapeCatalog.byId(piece)
                for (row in 0 until Board.SIZE) {
                    for (column in 0 until Board.SIZE) {
                        val anchor = Anchor(row, column)
                        val placement = place(state.board, shape, anchor)
                        val success = placement as? Placement.Success ?: continue
                        candidates++
                        val resolution = resolve(success.board)
                        val lines = resolution.rows.size + resolution.columns.size
                        val n = shape.size.toLong()
                        val expected = if (lines == 0) n else n + 12L * lines * lines + 4L * streak
                        val shapeMask = shapeMask(shape, anchor)
                        assertEquals("streak $streak slot $slot anchor ($row, $column)",
                            expected, immediateScore(occupied or shapeMask!!, shape.size, streak))
                        if (expected > best) best = expected
                    }
                }
            }
            assertTrue("expected candidates, got $candidates", candidates > 0)

            // The strategy picks a maximum-score candidate, and the
            // engine pays exactly that score for the chosen move.
            val chosen = BalanceStrategy.HIGHEST_IMMEDIATE_SCORE.nextStep(state)!!
            val chosenShape = ShapeCatalog.byId(state.deal.tray.pieces[chosen.slot]!!)
            val chosenScore = immediateScore(
                shapeMask(chosenShape, chosen.anchor)!! or occupied,
                chosenShape.size,
                streak,
            )
            assertEquals("streak $streak: strategy must pick a maximum", best, chosenScore)
            val result = play(state, PlayAction(state.deal.seed, state.turn, chosen.slot, chosen.anchor))
            val accepted = result as PlayResult.Accepted
            assertEquals("streak $streak: engine pays the chosen score", chosenScore, accepted.delta.pointsEarned)
        }
    }

    @Test
    fun `strategy feasibility contrasts with the move oracle`() {
        // On every visited state of a small sweep, the strategy finds a
        // move exactly when the independent oracle says one exists.
        for (seed in 0L..4L) {
            for (strategy in BalanceStrategy.entries) {
                var state = newGame(seed)
                var steps = 0
                while (state.phase == GamePhase.PLAYING && steps < SMALL_LIMIT) {
                    val step = strategy.nextStep(state)
                    assertEquals("seed $seed $strategy step $steps: oracle contrast",
                        MoveOracle.hasMove(state.board, state.deal.tray), step != null)
                    if (step == null) break
                    val result = play(state, PlayAction(state.deal.seed, state.turn, step.slot, step.anchor))
                    state = (result as PlayResult.Accepted).state
                    steps++
                }
            }
        }
        // A board where no piece fits: both strategies report no move
        // and the oracle agrees (only the dot fits on a checkerboard).
        val blocked = freeState(
            TestFixtures.checkerboard(),
            listOf(PieceId.of(10), PieceId.of(7), PieceId.of(2)),
        )
        assertTrue(MoveOracle.hasMove(blocked.board, blocked.deal.tray).not())
        for (strategy in BalanceStrategy.entries) {
            assertEquals("strategy $strategy must report no move", null, strategy.nextStep(blocked))
        }
    }

    // ----------------------------------------------------------------
    // Percentiles: nearest rank, exact integer arithmetic.
    // ----------------------------------------------------------------

    @Test
    fun `percentile uses the nearest rank with exact arithmetic`() {
        val ten = LongArray(10) { (it + 1).toLong() }
        assertEquals(1L, percentile(ten, 0))
        assertEquals(1L, percentile(ten, 10))
        assertEquals(5L, percentile(ten, 50))
        assertEquals(9L, percentile(ten, 90))
        assertEquals(10L, percentile(ten, 100))

        val single = longArrayOf(7L)
        assertEquals(7L, percentile(single, 10))
        assertEquals(7L, percentile(single, 50))
        assertEquals(7L, percentile(single, 90))

        // Nearest rank of four values: p25 -> rank 1, p50 -> rank 2
        // (the documented upper-median convention), p75 -> rank 3.
        val four = longArrayOf(10L, 20L, 30L, 40L)
        assertEquals(10L, percentile(four, 25))
        assertEquals(20L, percentile(four, 50))
        assertEquals(30L, percentile(four, 75))

        // 500 samples: p10 is rank ceil(10 * 500 / 100) = 50, computed
        // with integers. Floating point (0.1 * 500 = 50.000...4) would
        // give rank 51 and break the byte-identical runs of AC-2.
        val fiveHundred = LongArray(500) { (it + 1).toLong() }
        assertEquals(50L, percentile(fiveHundred, 10))
        assertEquals(250L, percentile(fiveHundred, 50))
        assertEquals(450L, percentile(fiveHundred, 90))
    }

    @Test
    fun `percentile rejects empty samples and out-of-range percents`() {
        assertThrows(IllegalArgumentException::class.java) { percentile(longArrayOf(), 50) }
        assertThrows(IllegalArgumentException::class.java) { percentile(longArrayOf(1L), -1) }
        assertThrows(IllegalArgumentException::class.java) { percentile(longArrayOf(1L), 101) }
    }

    // ----------------------------------------------------------------
    // Adventure: deterministic on a fixture and on the real content.
    // ----------------------------------------------------------------

    @Test
    fun `campaign simulation is deterministic on a fixture level`() {
        val level = CampaignLevel(
            id = "FX01",
            chapter = 1,
            board = listOf(
                "XXXXXX..",
                "........",
                "........",
                "........",
                "........",
                "........",
                "........",
                "........",
            ),
            trays = listOf(listOf(PieceId.of(1), PieceId.of(7), PieceId.of(5))),
            goalLines = 1,
            goalGems = 0,
        )
        for (strategy in BalanceStrategy.entries) {
            val first = simulateCampaign(level, 1, strategy, SWEEP_LIMIT)
            val second = simulateCampaign(level, 1, strategy, SWEEP_LIMIT)
            assertEquals("strategy $strategy: two runs must be identical", first, second)
            assertEquals("VICTORY", first.outcome)
            assertEquals(1, first.batchesPlayed)
        }
    }

    @Test
    fun `every real campaign level simulates deterministically with both strategies`() {
        val (version, levels) = loadCampaign()
        assertEquals(1, version)
        assertEquals(24, levels.size)
        for (level in levels) {
            for (strategy in BalanceStrategy.entries) {
                val result = simulateCampaign(level, version, strategy, SWEEP_LIMIT)
                assertTrue("level ${level.id} $strategy: unexpected outcome ${result.outcome}",
                    result.outcome in setOf("VICTORY", "BLOCKED", "OUT_OF_BATCHES", "TRUNCATED"))
                assertTrue("level ${level.id} $strategy: turns beyond the limit", result.turns <= SWEEP_LIMIT)
                assertTrue("level ${level.id} $strategy: batches played", result.batchesPlayed in 1..level.trays.size)
                assertEquals("level ${level.id} $strategy: level id", level.id, result.levelId)
                assertEquals("level ${level.id} $strategy: strategy", strategy, result.strategy)
            }
        }
        // The documented reference case: L01 with FIRST_LEGAL_MOVE wins
        // in one turn adding 14 (docs/RULES.md «Reference cases»).
        val l01 = levels.first { it.id == "L01" }
        val reference = simulateCampaign(l01, version, BalanceStrategy.FIRST_LEGAL_MOVE, SWEEP_LIMIT)
        assertEquals("VICTORY", reference.outcome)
        assertEquals(1L, reference.turns)
        assertEquals(14L, reference.points)
    }

    // ----------------------------------------------------------------
    // Out of scope: the extensive sweep never runs on push or PR.
    // ----------------------------------------------------------------

    @Test
    fun `the extensive sweep is opt-in and not wired to verification tasks`() {
        val script = buildScript()
        val occurrences = script.lines().filter { "balanceSimulation" in it }
        assertEquals("balanceSimulation must be registered exactly once", 1, occurrences.size)
        assertTrue("the registration must be a JavaExec task",
            occurrences.single().contains("tasks.register") && occurrences.single().contains("JavaExec"))
        for (line in script.lines()) {
            if ("balanceSimulation" in line) {
                for (wiring in listOf("dependsOn", "finalizedBy", "mustRunAfter")) {
                    assertTrue("balanceSimulation must not be wired with $wiring", wiring !in line)
                }
            }
        }
        // The sweep runs from the test source set (outside the APK).
        assertTrue("the sweep classpath must come from the test source set",
            "runtimeClasspath" in script)
    }

    // ----------------------------------------------------------------
    // Helpers.
    // ----------------------------------------------------------------

    private companion object {
        /** Small-scale limit for the per-push tests (seconds, not minutes). */
        const val SMALL_LIMIT = 60

        /** The sweep limit of the issue, used by the invariant tests. */
        const val SWEEP_LIMIT = 300

        /**
         * Builds a Free mode session with a hand-built tray over the
         * documented chain of seed 0 (state 3519870697 after the first
         * batch), the same pattern as ReferenceGameTraces and GameTest.
         */
        fun freeState(board: Board, tray: List<PieceId?>, streak: Int = 0): GameState = GameState(
            mode = GameMode.FREE,
            phase = GamePhase.PLAYING,
            board = board,
            deal = DealState(seed = 0L, state = 3519870697L, tray = dev.javiyt.blockgridrivals.engine.Tray(tray)),
            turn = 0L,
            points = 0L,
            streak = streak,
        )

        /** Plays [strategy] over [initial] and returns the steps it chose. */
        fun derivedActions(initial: GameState, strategy: BalanceStrategy, limit: Int): List<TraceStep> {
            var state = initial
            val actions = mutableListOf<TraceStep>()
            while (state.phase == GamePhase.PLAYING && state.turn < limit) {
                val step = strategy.nextStep(state) ?: break
                actions += step
                val result = play(state, PlayAction(state.deal.seed, state.turn, step.slot, step.anchor))
                state = (result as PlayResult.Accepted).state
            }
            return actions
        }

        /** Reads engine/build.gradle.kts walking up from the working directory. */
        fun buildScript(): String {
            var dir: File? = File(System.getProperty("user.dir"))
            while (dir != null) {
                val candidate = File(dir, "engine/build.gradle.kts")
                if (candidate.isFile) return candidate.readText()
                dir = dir.parentFile
            }
            throw AssertionError("engine/build.gradle.kts not found from ${System.getProperty("user.dir")}")
        }
    }
}