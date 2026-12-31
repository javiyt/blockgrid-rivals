package dev.javiyt.blockgridrivals.duel

import dev.javiyt.blockgridrivals.engine.GamePhase
import dev.javiyt.blockgridrivals.engine.PieceId
import dev.javiyt.blockgridrivals.engine.Tray
import dev.javiyt.blockgridrivals.engine.campaign.CampaignLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Acceptance criteria of docs/tasks/T29.md point 2 (issue #29):
 *
 * - AC-1a: the two initial states match for L01–L24 (two independent
 *   creations are content-equal, distinct instances and valid campaign
 *   sessions).
 * - AC-1b: changing a gem, a shape (piece index), the geometries or the
 *   last batch — its content, order or appending — changes the
 *   fingerprint; identical definitions always yield identical
 *   fingerprints, including from two separate parses.
 * - AC-1c: the round identifier (and with it any room/host metadata)
 *   never enters the canonical bytes.
 * - AC-1d: the canonical UTF-8 grammar and the pinned test vectors are
 *   the ones documented in docs/DUELS.md «Canonical challenge bytes».
 */
class ChallengeSpecTest {

    private val campaign = realCampaign()

    // ----------------------------------------------------------------
    // AC-1a: identical initial states for every level.
    // ----------------------------------------------------------------

    @Test
    fun `two independent initial states match for L01-L24`() {
        assertEquals(24, campaign.levels.size)
        campaign.levels.forEach { level ->
            // Two independent specs (different rounds) create their
            // sessions through separate calls: no shared mutable memory.
            val specA = ChallengeSpec.of(campaign, level, "round-a")
            val specB = ChallengeSpec.of(campaign, level, "round-b")
            val stateA = specA.initialState()
            val stateB = specB.initialState()

            assertEquals("initial states differ for ${level.id}", stateA, stateB)
            assertNotSame("initial states of ${level.id} share an instance", stateA, stateB)

            // Valid campaign session (docs/tasks/T13.md invariants).
            assertEquals(GamePhase.PLAYING, stateA.phase)
            assertEquals(0L, stateA.points)
            assertEquals(0L, stateA.turn)
            assertEquals(Tray(level.trays.first()), stateA.deal.tray)
            assertNotNull(stateA.campaign)
            assertEquals(level.id, stateA.campaign!!.levelId)
            assertEquals(campaign.version, stateA.campaign!!.contentVersion)
        }
    }

    // ----------------------------------------------------------------
    // AC-1b: fingerprint sensitivity to every content element.
    // ----------------------------------------------------------------

    @Test
    fun `changing any gem cell changes the fingerprint`() {
        // Real content: every gem of L09 (the first level with gems).
        val l09 = realLevel(campaign, "L09")
        val base = specOf(l09, "round-gems")
        val gemCells = l09.board.flatMapIndexed { row, text ->
            text.mapIndexedNotNull { column, symbol ->
                if (symbol == '*') row to column else null
            }
        }
        assertTrue("L09 is expected to carry gems", gemCells.isNotEmpty())
        gemCells.forEach { (row, column) ->
            val mutated = l09.copy(
                board = l09.board.mapIndexed { r, text ->
                    if (r != row) text else text.mapIndexed { c, symbol ->
                        if (c != column) symbol else '.'
                    }.joinToString("")
                },
            )
            assertNotEquals(
                "gem at ($row, $column) of ${l09.id} does not change the fingerprint",
                base.fingerprint,
                specOf(mutated, "round-gems").fingerprint,
            )
        }

        // Hand-built fixture: the same single change on its gem.
        val fixtureBase = fixtureSpec("round-fixture")
        val fixtureMutated = fixture.copy(
            board = fixture.board.map { row -> row.replace('*', '.') },
        )
        assertNotEquals(
            "the gem of the fixture does not change the fingerprint",
            fixtureBase.fingerprint,
            specOf(fixtureMutated, "round-fixture").fingerprint,
        )
    }

    @Test
    fun `changing any piece index changes the fingerprint`() {
        // Every batch/slot of L01: the index shifts by one within the
        // catalog range (0–11), so only the piece changes.
        val l01 = realLevel(campaign, "L01")
        val base = specOf(l01, "round-pieces")
        l01.trays.forEachIndexed { batch, tray ->
            tray.forEachIndexed { slot, piece ->
                val mutatedTray = tray.mapIndexed { s, other ->
                    if (s != slot) other else PieceId.of((piece.id + 1) % (PieceId.MAX_ID + 1))
                }
                val mutated = l01.copy(
                    trays = l01.trays.mapIndexed { b, other -> if (b != batch) other else mutatedTray },
                )
                assertNotEquals(
                    "piece index at batch $batch slot $slot of ${l01.id} does not change the fingerprint",
                    base.fingerprint,
                    specOf(mutated, "round-pieces").fingerprint,
                )
            }
        }
    }

    @Test
    fun `changing the geometry list changes the fingerprint`() {
        val l01 = realLevel(campaign, "L01")
        val base = specOf(l01, "round-shapes")
        // Swap the first two geometries of the contractual order.
        val swapped = base.shapes.toMutableList()
        val firstShape = swapped[0]
        swapped[0] = swapped[1]
        swapped[1] = firstShape
        assertNotEquals(
            "the geometry list does not change the fingerprint",
            base.fingerprint,
            base.copy(shapes = swapped).fingerprint,
        )
    }

    @Test
    fun `changing, appending or reordering the last batch changes the fingerprint`() {
        val l01 = realLevel(campaign, "L01")
        val base = specOf(l01, "round-batches")

        // Content of the last batch: shift its first piece index.
        val lastBatch = l01.trays.last()
        val mutatedLast = lastBatch.toMutableList()
        mutatedLast[0] = PieceId.of((lastBatch.first().id + 1) % (PieceId.MAX_ID + 1))
        val changedContent = l01.copy(trays = l01.trays.dropLast(1) + listOf(mutatedLast))
        assertNotEquals(
            "the content of the last batch does not change the fingerprint",
            base.fingerprint,
            specOf(changedContent, "round-batches").fingerprint,
        )

        // Batch order: reversing the batches changes the canonical order.
        val reordered = l01.copy(trays = l01.trays.reversed())
        assertNotEquals(
            "reordering the batches does not change the fingerprint",
            base.fingerprint,
            specOf(reordered, "round-batches").fingerprint,
        )

        // Appended batch: the file order grows by one batch.
        val appended = l01.copy(trays = l01.trays + listOf(lastBatch))
        assertNotEquals(
            "appending a batch does not change the fingerprint",
            base.fingerprint,
            specOf(appended, "round-batches").fingerprint,
        )
    }

    @Test
    fun `fingerprint is reproducible across parses`() {
        // Two separate parses of the same file produce byte-identical
        // canonical text and the same fingerprint.
        val first = ChallengeSpec.of(realCampaign(), realLevel(realCampaign(), "L01"), "round-x")
        val second = ChallengeSpec.of(realCampaign(), realLevel(realCampaign(), "L01"), "round-x")
        assertEquals(first.canonicalText, second.canonicalText)
        assertEquals(first.fingerprint, second.fingerprint)
        assertTrue(first.canonicalBytes.contentEquals(second.canonicalBytes))
    }

    // ----------------------------------------------------------------
    // AC-1c: the round identifier never enters the canonical bytes.
    // ----------------------------------------------------------------

    @Test
    fun `roundId does not affect fingerprint or initial state`() {
        val l01 = realLevel(campaign, "L01")
        val first = ChallengeSpec.of(campaign, l01, "round-2026-12-31-host-a")
        val second = ChallengeSpec.of(campaign, l01, "round-2026-12-31-host-b")
        assertEquals(first.canonicalText, second.canonicalText)
        assertEquals(first.fingerprint, second.fingerprint)
        assertEquals(first.initialState(), second.initialState())
    }

    // ----------------------------------------------------------------
    // AC-1d: the documented vectors (docs/DUELS.md).
    // ----------------------------------------------------------------

    @Test
    fun `canonical bytes and fingerprint match the documented vectors`() {
        // Vector 1: the hand-built fixture.
        val fixture = fixtureSpec("round-fixture")
        assertEquals(FIXTURE_CANONICAL_TEXT, fixture.canonicalText)
        assertEquals(FIXTURE_FINGERPRINT, fixture.fingerprint)

        // Vector 2: the real L01.
        val l01 = realLevel(campaign, "L01")
        val l01Spec = ChallengeSpec.of(campaign, l01, "round-l01")
        assertEquals(L01_CANONICAL_TEXT, l01Spec.canonicalText)
        assertEquals(L01_FINGERPRINT, l01Spec.fingerprint)

        // The fingerprint format: 64 lowercase hex characters.
        listOf(fixture.fingerprint, l01Spec.fingerprint).forEach { fp ->
            assertEquals(64, fp.length)
            assertTrue("fingerprint is not lowercase hex: $fp", fp.all { it in "0123456789abcdef" })
        }
    }

    // ----------------------------------------------------------------
    // Grammar-injection defenses (docs/DUELS.md «Canonical challenge bytes»).
    // ----------------------------------------------------------------

    @Test
    fun `invalid definitions are rejected before any canonical text is built`() {
        val l01 = realLevel(campaign, "L01")

        // Blank round identifier.
        rejection("blank roundId") {
            ChallengeSpec.of(campaign, l01, "  ")
        }

        // Level id with grammar separators or control characters.
        rejection("level id with a separator") {
            ChallengeSpec(
                roundId = "r",
                catalogVersion = 1,
                shapes = campaign.shapes,
                level = l01.copy(id = "L01\nboard:EVIL"),
            )
        }

        // Piece index outside the shapes list.
        rejection("piece index outside the shapes list") {
            ChallengeSpec(
                roundId = "r",
                catalogVersion = 1,
                shapes = campaign.shapes.take(2),
                level = l01,
            )
        }

        // Geometry with a canonical separator character.
        rejection("geometry with a separator") {
            ChallengeSpec(
                roundId = "r",
                catalogVersion = 1,
                shapes = campaign.shapes + "X:Y",
                level = l01,
            )
        }

        // Board row with an invalid symbol.
        rejection("invalid board symbol") {
            ChallengeSpec(
                roundId = "r",
                catalogVersion = 1,
                shapes = campaign.shapes,
                level = l01.copy(board = l01.board.mapIndexed { r, row -> if (r == 0) "ooooXXXX" else row }),
            )
        }
    }

    // ----------------------------------------------------------------
    // Helpers.
    // ----------------------------------------------------------------

    private val fixture: CampaignLevel
        get() = handBuiltLevel(
            id = "T29",
            board = listOf(
                "..*.....",
                "........",
                "........",
                "........",
                "........",
                "........",
                "........",
                "........",
            ),
            trays = listOf(listOf(0, 1, 2), listOf(3, 4, 5)),
            goalLines = 1,
            goalGems = 0,
        )

    private fun fixtureSpec(roundId: String) = ChallengeSpec(
        roundId = roundId,
        catalogVersion = campaign.version,
        shapes = campaign.shapes,
        level = fixture,
    )

    private fun specOf(level: CampaignLevel, roundId: String) =
        ChallengeSpec.of(campaign, level, roundId)

    private fun rejection(what: String, block: () -> Any?) {
        try {
            block()
        } catch (expected: IllegalArgumentException) {
            return
        }
        throw AssertionError("expected an IllegalArgumentException for: $what")
    }

    // The vectors below are pinned in docs/DUELS.md; the test re-derives
    // them through the production path.
    companion object {
        // Vector 1: hand-built fixture (docs/DUELS.md «Canonical challenge bytes»).
        private const val FIXTURE_CANONICAL_TEXT =
            "bgrd-challenge:1\n" +
                "protocol:1\n" +
                "scoring:1\n" +
                "catalog:1\n" +
                "level:T29\n" +
                "shapes:X,XX,X/X,XXX,X/X/X,X./XX,.X/XX,XX/XX,XXX/.X.,.XX/XX.,XXXX,X./X./XX\n" +
                "board:..*.....\n" +
                "board:........\n" +
                "board:........\n" +
                "board:........\n" +
                "board:........\n" +
                "board:........\n" +
                "board:........\n" +
                "board:........\n" +
                "batch:0:0,1,2\n" +
                "batch:1:3,4,5\n" +
                "goals:1,0\n"
        private const val FIXTURE_FINGERPRINT =
            "ba08a2047c877f79e87370cf908497a7c24611e291d6d65a2bf88ed22c75c9d0"

        // Vector 2: the real L01 (docs/DUELS.md «Canonical challenge bytes»).
        private const val L01_CANONICAL_TEXT =
            "bgrd-challenge:1\n" +
                "protocol:1\n" +
                "scoring:1\n" +
                "catalog:1\n" +
                "level:L01\n" +
                "shapes:X,XX,X/X,XXX,X/X/X,X./XX,.X/XX,XX/XX,XXX/.X.,.XX/XX.,XXXX,X./X./XX\n" +
                "board:XXXXXX..\n" +
                "board:........\n" +
                "board:........\n" +
                "board:........\n" +
                "board:........\n" +
                "board:........\n" +
                "board:........\n" +
                "board:........\n" +
                "batch:0:1,7,5\n" +
                "batch:1:5,5,11\n" +
                "goals:1,0\n"
        private const val L01_FINGERPRINT =
            "753226ac3a4a4da66b7e616f10e10ed3e13491e617a5e4e884b736ee5e1777e7"
    }
}