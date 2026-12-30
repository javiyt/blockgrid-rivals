package dev.javiyt.blockgridrivals.app.save

import dev.javiyt.blockgridrivals.engine.Cell
import dev.javiyt.blockgridrivals.engine.EndReason
import dev.javiyt.blockgridrivals.engine.GameMode
import dev.javiyt.blockgridrivals.engine.GamePhase
import dev.javiyt.blockgridrivals.engine.newGame
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Validation criteria of docs/tasks/T17.md (issue #17) and
 * docs/tasks/T18.md (issue #18): the validator is a pure function that
 * classifies every damaged document as [SaveValidation.Corrupted] and
 * every newer one as [SaveValidation.FutureVersion], without ever
 * throwing (the engine constructors that validate ranges run only after
 * these checks).
 *
 * Schema v2 (T18) validates one slot per mode: each present slot is
 * checked and reconstructed independently, the slot prefix fixes the
 * mode, and the document-level revision must be non-negative.
 *
 * Reproducible data: the Free documents derive from `newGame(0)` (the
 * seed of the existing ViewModel regressions) and the campaign document
 * mirrors the shape the engine produces for L01 (batch [1, 7, 5] is the
 * real content, but the validator only needs the invariant shape).
 */
class SaveValidatorTest {

    private fun validFree(): SaveDocument = SaveDocument.fromEngine(newGame(0L))

    private fun freeDocument(transform: (SavedSession) -> SavedSession): SaveDocument {
        val base = validFree()
        return base.copy(freeSession = transform(requireNotNull(base.freeSession)))
    }

    /** A campaign session shape the engine can produce, goals not met yet. */
    private fun campaignSession(): SavedSession = SavedSession(
        mode = GameMode.CAMPAIGN,
        phase = GamePhase.PLAYING,
        endReason = EndReason.NONE,
        board = List(8) { "........" },
        seed = 12345L,
        dealState = 0L,
        tray = listOf(1, 7, 5),
        turn = 0L,
        points = 0L,
        streak = 0,
        campaign = SavedCampaign(
            levelId = "L01",
            contentVersion = 1,
            trays = listOf(listOf(1, 7, 5), listOf(5, 5, 11)),
            goalLines = 1,
            goalGems = 0,
            batchIndex = 0,
            lines = 0,
            gems = 0,
            remainingGems = emptyList(),
        ),
    )

    private fun validCampaign(): SaveDocument =
        validFree().copy(freeSession = null, campaignSession = campaignSession())

    @Test
    fun `a future schema version is classified apart from corruption`() {
        // T20 bumped the format to v4 (the stamp calendar): the future
        // version is the next one, never the current.
        val future = SaveSchema.SUPPORTED_SCHEMA_VERSION + 1
        val result = SaveValidator.validate(validFree().copy(schemaVersion = future))
        assertEquals(SaveValidation.FutureVersion(future), result)
    }

    @Test
    fun `an older schema version or an incompatible rules version is damaged`() {
        // The reader migrates v1 documents before the validator runs; a
        // document that reaches the validator below the supported version
        // has no migration path and is damaged (docs/tasks/T18.md D1).
        assertTrue(
            SaveValidator.validate(validFree().copy(schemaVersion = 0)) is SaveValidation.Corrupted,
        )
        assertTrue(
            SaveValidator.validate(validFree().copy(schemaVersion = 1)) is SaveValidation.Corrupted,
        )
        assertTrue(
            SaveValidator.validate(validFree().copy(rulesVersion = 2)) is SaveValidation.Corrupted,
        )
    }

    @Test
    fun `a piece id outside the catalog is damaged and never reaches the constructors`() {
        // AC-1/AC-2: IDs 12 and -1 are outside catalog v1 (docs/RULES.md);
        // the result must be Corrupted, not an IllegalArgumentException
        // from PieceId.of — the checks run before any engine construction.
        listOf(12, -1).forEach { bad ->
            val document = freeDocument { it.copy(tray = listOf(bad, 3, 9)) }
            val result = SaveValidator.validate(document)
            assertTrue("piece ID $bad must be Corrupted but got $result", result is SaveValidation.Corrupted)
        }

        val campaign = validCampaign()
        val campaignSlot = requireNotNull(campaign.campaignSession)
        val badBatch = campaign.copy(
            campaignSession = campaignSlot.copy(
                campaign = requireNotNull(campaignSlot.campaign)
                    .copy(trays = listOf(listOf(12, 7, 5))),
            ),
        )
        assertTrue(
            "a campaign piece ID outside the catalog must be Corrupted",
            SaveValidator.validate(badBatch) is SaveValidation.Corrupted,
        )
    }

    @Test
    fun `negative counters and an out-of-range generator state are damaged`() {
        val cases = listOf(
            "negative turn" to freeDocument { it.copy(turn = -1L) },
            "negative points" to freeDocument { it.copy(points = -1L) },
            "negative streak" to freeDocument { it.copy(streak = -1) },
            "negative record" to validFree().copy(record = -1L),
            "negative revision" to validFree().copy(revision = -1L),
            "generator state above 32 bits" to freeDocument { it.copy(dealState = 4294967296L) },
            "negative generator state" to freeDocument { it.copy(dealState = -1L) },
        )
        cases.forEach { (name, document) ->
            val result = SaveValidator.validate(document)
            assertTrue("$name must be Corrupted but got $result", result is SaveValidation.Corrupted)
        }
    }

    @Test
    fun `the slot prefix fixes the mode`() {
        // T18 D1: the free slot carries a Free session and the campaign
        // slot carries a Campaign session; crossing them is damaged data.
        val campaignInFree = validFree().copy(freeSession = campaignSession())
        val result = SaveValidator.validate(campaignInFree)
        assertTrue(
            "a campaign session in the free slot must be Corrupted but got $result",
            result is SaveValidation.Corrupted,
        )

        val freeInCampaign = validCampaign().copy(
            campaignSession = requireNotNull(validFree().freeSession),
        )
        val result2 = SaveValidator.validate(freeInCampaign)
        assertTrue(
            "a free session in the campaign slot must be Corrupted but got $result2",
            result2 is SaveValidation.Corrupted,
        )
    }

    @Test
    fun `the phase must agree with the mode goals and the end reason`() {
        val cases = listOf(
            "Free with WON" to freeDocument {
                it.copy(phase = GamePhase.WON, endReason = EndReason.VICTORY)
            },
            "playing with an end reason" to freeDocument { it.copy(endReason = EndReason.BLOCKED) },
            "lost without an end reason" to freeDocument {
                it.copy(phase = GamePhase.LOST, tray = listOf(1, 2, 3), board = blockedBoard())
            },
            "Free defeat with VICTORY" to freeDocument {
                it.copy(
                    phase = GamePhase.LOST,
                    endReason = EndReason.VICTORY,
                    tray = listOf(1, 2, 3),
                    board = blockedBoard(),
                )
            },
            "campaign defeat with VICTORY" to validCampaign().let { base ->
                val slot = requireNotNull(base.campaignSession)
                base.copy(
                    campaignSession = slot.copy(
                        phase = GamePhase.LOST,
                        endReason = EndReason.VICTORY,
                    ),
                )
            },
        )
        cases.forEach { (name, document) ->
            val result = SaveValidator.validate(document)
            assertTrue("$name must be Corrupted but got $result", result is SaveValidation.Corrupted)
        }

        // A won campaign session with the goals met is coherent.
        val campaign = validCampaign()
        val slot = requireNotNull(campaign.campaignSession)
        val won = campaign.copy(
            campaignSession = slot.copy(
                phase = GamePhase.WON,
                endReason = EndReason.VICTORY,
                campaign = requireNotNull(slot.campaign)
                    .copy(lines = 1, gems = 0),
            ),
        )
        assertTrue(
            "a won session with the goals met must validate",
            SaveValidator.validate(won) is SaveValidation.Success,
        )
    }

    @Test
    fun `an empty tray must match the batch-end invariants`() {
        val campaign = validCampaign()
        val slot = requireNotNull(campaign.campaignSession)
        val emptyTray = listOf<Int?>(null, null, null)

        // A playing session never has an empty tray: the engine loads the
        // next batch inside the same move (docs/RULES.md step 4).
        assertTrue(
            SaveValidator.validate(
                campaign.copy(campaignSession = slot.copy(tray = emptyTray)),
            ) is SaveValidation.Corrupted,
        )

        // The exhausted-batches defeat is the only non-winning empty tray.
        val exhausted = campaign.copy(
            campaignSession = slot.copy(
                tray = emptyTray,
                phase = GamePhase.LOST,
                endReason = EndReason.OUT_OF_BATCHES,
                campaign = requireNotNull(slot.campaign).copy(batchIndex = 2),
            ),
        )
        assertTrue(
            "an exhausted-batches defeat must validate",
            SaveValidator.validate(exhausted) is SaveValidation.Success,
        )

        // An empty tray with batches left is damaged whatever the phase.
        assertTrue(
            SaveValidator.validate(
                campaign.copy(
                    campaignSession = slot.copy(
                        tray = emptyTray,
                        phase = GamePhase.LOST,
                        endReason = EndReason.OUT_OF_BATCHES,
                    ),
                ),
            ) is SaveValidation.Corrupted,
        )

        // Exhausted batches with a non-empty tray cannot exist.
        assertTrue(
            SaveValidator.validate(
                campaign.copy(
                    campaignSession = slot.copy(
                        campaign = requireNotNull(slot.campaign).copy(batchIndex = 2),
                    ),
                ),
            ) is SaveValidation.Corrupted,
        )
    }

    @Test
    fun `hasMove coherence is checked with the pure engine query`() {
        // Isolated empty cells on the diagonal: no adjacent pair, no trio,
        // so the pieces pairH (1), pairV (2) and trioH (3) have no move.
        val blocked = blockedBoard()

        val lostBlocked = freeDocument {
            it.copy(
                board = blocked,
                phase = GamePhase.LOST,
                endReason = EndReason.BLOCKED,
                tray = listOf(1, 2, 3),
            )
        }
        assertTrue(
            "a blocked defeat with no move must validate",
            SaveValidator.validate(lostBlocked) is SaveValidation.Success,
        )

        // The same board with the dot (piece 0) has a move: the isolated
        // cell (0, 0) accepts it, so LOST is incoherent.
        val lostButMovable = lostBlocked.copy(
            freeSession = requireNotNull(lostBlocked.freeSession).copy(tray = listOf(0, 2, 3)),
        )
        assertTrue(
            "a lost session with a move left must be Corrupted",
            SaveValidator.validate(lostButMovable) is SaveValidation.Corrupted,
        )

        // A playing session with no move left is damaged.
        val playingBlocked = freeDocument { it.copy(board = blocked, tray = listOf(1, 2, 3)) }
        assertTrue(
            "a playing session with no move must be Corrupted",
            SaveValidator.validate(playingBlocked) is SaveValidation.Corrupted,
        )
    }

    @Test
    fun `a gem on an empty cell is damaged`() {
        val campaign = validCampaign()
        val slot = requireNotNull(campaign.campaignSession)

        val badGem = campaign.copy(
            campaignSession = slot.copy(
                campaign = requireNotNull(slot.campaign)
                    .copy(remainingGems = listOf(Cell(7, 7)), gems = 1),
            ),
        )
        assertTrue(
            "a gem on an empty cell must be Corrupted",
            SaveValidator.validate(badGem) is SaveValidation.Corrupted,
        )

        // A gem on an occupied cell is coherent (docs/RULES.md: a gem is
        // an occupied block).
        val goodGem = campaign.copy(
            campaignSession = slot.copy(
                board = List(8) { row -> if (row == 7) "X......." else "........" },
                campaign = requireNotNull(slot.campaign)
                    .copy(remainingGems = listOf(Cell(7, 0)), gems = 1),
            ),
        )
        assertTrue(
            "a gem on an occupied cell must validate",
            SaveValidator.validate(goodGem) is SaveValidation.Success,
        )
    }

    @Test
    fun `unlock entries must be unique and well formed`() {
        val cases = listOf(
            "duplicate level" to validFree().copy(
                unlocks = listOf(
                    SavedLevelProgress("L01", completed = true, bestScore = 16L),
                    SavedLevelProgress("L01", completed = false, bestScore = 0L),
                ),
            ),
            "empty level id" to validFree().copy(
                unlocks = listOf(SavedLevelProgress("", completed = true, bestScore = 0L)),
            ),
            "negative best score" to validFree().copy(
                unlocks = listOf(SavedLevelProgress("L01", completed = true, bestScore = -1L)),
            ),
        )
        cases.forEach { (name, document) ->
            val result = SaveValidator.validate(document)
            assertTrue("$name must be Corrupted but got $result", result is SaveValidation.Corrupted)
        }
    }

    @Test
    fun `unknown or malformed preferences are damaged`() {
        assertTrue(
            SaveValidator.validate(validFree().copy(preferences = mapOf("mood" to "true"))) is
                SaveValidation.Corrupted,
        )
        assertTrue(
            SaveValidator.validate(
                validFree().copy(preferences = mapOf(SaveSchema.PREF_SOUND to "maybe")),
            ) is SaveValidation.Corrupted,
        )
        // T24 (docs/tasks/T24.md): every preference is an optional
        // boolean, so the boolean check applies to the new feedback
        // keys too — only "true" and "false" are valid values.
        listOf(
            SaveSchema.PREF_EFFECTS to "yes",
            SaveSchema.PREF_VIBRATION to "1",
            SaveSchema.PREF_REDUCED_MOTION to "",
        ).forEach { (key, value) ->
            assertTrue(
                "preference $key=$value must be Corrupted",
                SaveValidator.validate(validFree().copy(preferences = mapOf(key to value))) is
                    SaveValidation.Corrupted,
            )
        }
        // The four T24 keys are valid booleans: the document validates.
        assertTrue(
            "a document with the four feedback preferences must be valid",
            SaveValidator.validate(
                validFree().copy(
                    preferences = mapOf(
                        SaveSchema.PREF_EFFECTS to "true",
                        SaveSchema.PREF_SOUND to "false",
                        SaveSchema.PREF_VIBRATION to "true",
                        SaveSchema.PREF_REDUCED_MOTION to "false",
                    ),
                ),
            ) is SaveValidation.Success,
        )
    }

    @Test
    fun `mode and campaign progress must agree`() {
        val freeWithCampaign = freeDocument {
            it.copy(campaign = campaignSession().campaign)
        }
        assertTrue(
            "a Free session with campaign progress must be Corrupted",
            SaveValidator.validate(freeWithCampaign) is SaveValidation.Corrupted,
        )

        val campaignWithout = validCampaign().let { base ->
            val slot = requireNotNull(base.campaignSession)
            base.copy(campaignSession = slot.copy(campaign = null))
        }
        assertTrue(
            "a Campaign session without progress must be Corrupted",
            SaveValidator.validate(campaignWithout) is SaveValidation.Corrupted,
        )
    }

    @Test
    fun `each present slot is restored independently`() {
        // T18 AC-4: the two slots coexist; both engine states come back
        // and a document without a slot restores `null` for that mode.
        val both = validFree().copy(campaignSession = campaignSession())
        val result = SaveValidator.validate(both)
        assertTrue("expected Success but got $result", result is SaveValidation.Success)
        val save = (result as SaveValidation.Success).save
        assertNotNull(save.freeState)
        assertNotNull(save.campaignState)
        assertEquals(newGame(0L), save.freeState)
        assertEquals(campaignSession().toEngine(), save.campaignState)

        // A document with only the campaign slot restores no free state.
        val onlyCampaign = SaveValidator.validate(validCampaign())
        assertTrue("expected Success but got $onlyCampaign", onlyCampaign is SaveValidation.Success)
        assertNull((onlyCampaign as SaveValidation.Success).save.freeState)
        assertNotNull(onlyCampaign.save.campaignState)

        // A document without any slot is valid: the modes were never
        // played (or were discarded).
        val empty = SaveValidator.validate(validFree().copy(freeSession = null))
        assertTrue("expected Success but got $empty", empty is SaveValidation.Success)
        assertNull((empty as SaveValidation.Success).save.freeState)
        assertNull(empty.save.campaignState)
    }

    @Test
    fun `a damaged slot does not hide the other`() {
        // One slot damaged makes the document Corrupted, and the reason
        // names the damaged slot ("free"), never the healthy one.
        val both = validFree().copy(
            campaignSession = campaignSession(),
            freeSession = requireNotNull(validFree().freeSession).copy(tray = listOf(12, 3, 9)),
        )
        val result = SaveValidator.validate(both)
        assertTrue("expected Corrupted but got $result", result is SaveValidation.Corrupted)
        val corrupted = result as SaveValidation.Corrupted
        assertTrue(
            "the reason must name the damaged slot: ${corrupted.reason}",
            corrupted.reason.contains("free"),
        )
    }

    /**
     * Board with empty cells only at (0,0), (2,2), (4,4) and (6,6):
     * isolated cells, so no horizontal or vertical pair of pieces fits
     * (docs/RULES.md: the checkerboard blocks pairs; here even the dot
     * only fits because its cells are isolated).
     */
    private fun blockedBoard(): List<String> = List(8) { row ->
        buildString {
            repeat(8) { column ->
                append(if (row == column && row % 2 == 0) '.' else 'X')
            }
        }
    }
}