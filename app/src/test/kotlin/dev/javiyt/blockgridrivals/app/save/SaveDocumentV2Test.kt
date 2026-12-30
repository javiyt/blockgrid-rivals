package dev.javiyt.blockgridrivals.app.save

import dev.javiyt.blockgridrivals.engine.Anchor
import dev.javiyt.blockgridrivals.engine.Board
import dev.javiyt.blockgridrivals.engine.CampaignProgress
import dev.javiyt.blockgridrivals.engine.Cell
import dev.javiyt.blockgridrivals.engine.EndReason
import dev.javiyt.blockgridrivals.engine.GameMode
import dev.javiyt.blockgridrivals.engine.GamePhase
import dev.javiyt.blockgridrivals.engine.GameState
import dev.javiyt.blockgridrivals.engine.PieceId
import dev.javiyt.blockgridrivals.engine.PlayAction
import dev.javiyt.blockgridrivals.engine.PlayResult
import dev.javiyt.blockgridrivals.engine.campaign.CampaignLevel
import dev.javiyt.blockgridrivals.engine.campaignSessionId
import dev.javiyt.blockgridrivals.engine.newCampaignGame
import dev.javiyt.blockgridrivals.engine.newGame
import dev.javiyt.blockgridrivals.engine.play
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Document-model criteria of docs/tasks/T18.md (issue #18), the v2
 * shape that backs AC-4 («one session per mode») and the revision
 * counter of AC-3:
 *
 * - `SaveDocument.fromEngine` fills only the slot matching the mode and
 *   starts the revision at zero; the two slots coexist in one document
 *   and round-trip deterministically through the codec.
 * - The migration of docs/tasks/T18.md D1: a v1 document read by the
 *   current build becomes a v2 document whose session lands in the slot
 *   matching its mode, with `revision = 0` and the document-level record,
 *   unlocks and preferences untouched (fixture `saves/v1_free_midgame.txt`).
 * - A future schema version is data, not corruption: it parses and only
 *   [SaveValidator] gates it (fixture `saves/v5_future.txt`; T20 bumped
 *   the format to v4, so the future fixture is v5).
 * - The session mirrors the engine state field by field (board, tray,
 *   generator state, turn, points, streak) and the campaign progress
 *   mirrors [CampaignProgress], so a restored session is the same
 *   session (AC-1).
 *
 * Reproducible data: seed 0 (the seed of the existing ViewModel
 * regressions) and the L01 batch shape of the real campaign. No test is
 * disabled.
 */
class SaveDocumentV2Test {

    @Test
    fun `fromEngine fills only the slot matching the mode`() {
        // A Free session fills the `free.` slot and leaves the campaign
        // slot empty; the revision starts at zero and the header carries
        // the supported schema and rules versions (T18 D1).
        val free = SaveDocument.fromEngine(newGame(0L))
        assertEquals(SaveSchema.SUPPORTED_SCHEMA_VERSION, free.schemaVersion)
        assertEquals(SaveSchema.RULES_VERSION, free.rulesVersion)
        assertEquals(0L, free.revision)
        assertEquals(GameMode.FREE, requireNotNull(free.freeSession).mode)
        assertNull("a Free document must not fill the campaign slot", free.campaignSession)

        // The campaign direction: the session carries the level progress
        // and the Free slot stays empty (one session per mode).
        val campaignState = newCampaignGame(
            level = referenceLevel(),
            contentVersion = campaignVersion(),
        )
        val campaign = SaveDocument.fromEngine(campaignState)
        assertEquals(0L, campaign.revision)
        assertNull("a campaign document must not fill the free slot", campaign.freeSession)
        val slot = requireNotNull(campaign.campaignSession)
        assertEquals(GameMode.CAMPAIGN, slot.mode)
        assertEquals(GamePhase.PLAYING, slot.phase)
        val progress = requireNotNull(slot.campaign)
        assertEquals("L01", progress.levelId)
        assertEquals(campaignVersion(), progress.contentVersion)
        assertEquals(campaignSessionId(campaignVersion(), "L01"), slot.seed)
    }

    @Test
    fun `both mode slots coexist and round-trip deterministically`() {
        // AC-4: one stored document carries a Free session and a campaign
        // session at once; the codec emits both slots plus the revision,
        // and the same document always produces the same bytes.
        val document = SaveDocument.fromEngine(newGame(0L)).copy(
            revision = 7L,
            campaignSession = campaignSlot(),
        )

        val text = SaveSerializer.serialize(document)
        assertTrue(text.contains("free.mode=FREE"))
        assertTrue(text.contains("campaign.mode=CAMPAIGN"))
        assertTrue(text.contains("revision=7"))
        assertEquals(
            "the same document must always produce the same bytes",
            text,
            SaveSerializer.serialize(document),
        )

        val parsed = SaveSerializer.parse(text)
        assertTrue("expected Success but got $parsed", parsed is ParseResult.Success)
        val restored = (parsed as ParseResult.Success).document
        assertEquals(document, restored)
        assertEquals(7L, restored.revision)
        assertTrue(
            "a document with both slots must validate",
            SaveValidator.validate(document) is SaveValidation.Success,
        )
    }

    @Test
    fun `a v1 free document migrates to v2 preserving session record and unlocks`() {
        // The migration lives in the reader (T18 D1): the fixture is a v1
        // Free document; on read its session becomes the `free.` slot, the
        // revision starts at zero and the document-level data survives.
        val parsed = SaveSerializer.parse(fixture("v1_free_midgame.txt"))
        assertTrue("expected Success but got $parsed", parsed is ParseResult.Success)
        val document = (parsed as ParseResult.Success).document

        assertEquals(SaveSchema.SUPPORTED_SCHEMA_VERSION, document.schemaVersion)
        assertEquals(0L, document.revision)
        assertNull("a Free v1 document must not fill the campaign slot", document.campaignSession)
        val free = requireNotNull(document.freeSession)
        assertEquals(GameMode.FREE, free.mode)
        assertEquals(3L, free.turn)
        assertEquals(9L, free.points)

        // The record, unlocks and preferences are document-level data and
        // survive the migration untouched.
        assertEquals(49L, document.record)
        assertEquals(
            listOf(SavedLevelProgress("L01", completed = true, bestScore = 16L)),
            document.unlocks,
        )
        assertEquals(mapOf(SaveSchema.PREF_SOUND to "true"), document.preferences)

        // The migrated document serializes with the v2 slot keys and
        // round-trips; the next save persists the migrated shape.
        val text = SaveSerializer.serialize(document)
        assertTrue("the migrated document must use the v2 slot keys", text.contains("free.mode=FREE"))
        val again = SaveSerializer.parse(text)
        assertTrue("expected Success but got $again", again is ParseResult.Success)
        assertEquals(document, (again as ParseResult.Success).document)
    }

    @Test
    fun `a v1 campaign document migrates to the campaign slot`() {
        // The campaign keys of a v1 document travel with the session into
        // the `campaign.` slot (T18 AC-4).
        val parsed = SaveSerializer.parse(v1CampaignText())
        assertTrue("expected Success but got $parsed", parsed is ParseResult.Success)
        val document = (parsed as ParseResult.Success).document

        assertEquals(SaveSchema.SUPPORTED_SCHEMA_VERSION, document.schemaVersion)
        assertEquals(0L, document.revision)
        assertNull("a campaign v1 document must not fill the free slot", document.freeSession)
        val campaignSlot = requireNotNull(document.campaignSession)
        assertEquals(GameMode.CAMPAIGN, campaignSlot.mode)
        assertEquals("L01", requireNotNull(campaignSlot.campaign).levelId)
        assertTrue(
            "the migrated campaign document must validate",
            SaveValidator.validate(document) is SaveValidation.Success,
        )
    }

    @Test
    fun `a future schema fixture is data and the validator gates it`() {
        // The fixture carries the current slot shape with a newer
        // version (T20 bumped the format to v4, so the future is v5):
        // it parses as data and only the validator gates it (T17 AC-2).
        val parsed = SaveSerializer.parse(fixture("v5_future.txt"))
        assertTrue("expected Success but got $parsed", parsed is ParseResult.Success)
        val document = (parsed as ParseResult.Success).document
        assertEquals(SaveSchema.SUPPORTED_SCHEMA_VERSION + 1, document.schemaVersion)
        assertEquals(0L, document.revision)
        assertTrue(
            "the validator, not the parser, owns the version gate",
            SaveValidator.validate(document) is SaveValidation.FutureVersion,
        )
    }

    @Test
    fun `the session mirrors the engine state field by field`() {
        // AC-1: the saved session is the session — board, tray, generator
        // state, turn, points and streak all come back identical (the
        // store-level proof of `GameSaveStoreTest`).
        val state = midGameFreeState()
        val session = SavedSession.fromEngine(state)
        assertEquals(state, session.toEngine())

        assertEquals(state.turn, session.turn)
        assertEquals(state.points, session.points)
        assertEquals(state.streak, session.streak)
        assertEquals(state.deal.seed, session.seed)
        assertEquals(state.deal.state, session.dealState)
        assertEquals(state.deal.tray.pieces.map { piece -> piece?.id }, session.tray)
        // The occupied cells of the move survive as `X` rows.
        assertTrue(session.board.any { row -> row.contains('X') })
        assertNull("a Free session carries no campaign progress", session.campaign)
    }

    @Test
    fun `the campaign progress mirrors field by field`() {
        // The campaign slot mirrors [CampaignProgress] exactly, gems
        // included (docs/RULES.md: a gem is an occupied block).
        val progress = CampaignProgress(
            levelId = "L01",
            contentVersion = 1,
            trays = listOf(listOf(PieceId.of(1), PieceId.of(7), PieceId.of(5))),
            goalLines = 1,
            goalGems = 2,
            batchIndex = 0,
            lines = 1,
            gems = 1,
            remainingGems = setOf(Cell(7, 0)),
        )
        val saved = SavedCampaign.fromProgress(progress)
        assertEquals(progress, saved.toProgress())
        assertEquals("L01", saved.levelId)
        assertEquals(listOf(listOf(1, 7, 5)), saved.trays)
        assertEquals(1, saved.lines)
        assertEquals(listOf(Cell(7, 0)), saved.remainingGems)
    }

    /** Reads a fixture from the test resources. */
    private fun fixture(name: String): String {
        val stream = javaClass.getResourceAsStream("/saves/$name")
            ?: throw IllegalStateException("missing test fixture saves/$name")
        return stream.bufferedReader().use { it.readText() }
    }

    /**
     * A real Free session from seed 0 after one accepted move: pairV
     * (slot 0) at (0, 0), the move the existing ViewModel regressions
     * use. Occupied cells, points and turn are engine data.
     */
    private fun midGameFreeState(): GameState {
        val state = newGame(0L)
        val result = play(
            state,
            PlayAction(state.deal.seed, state.turn, 0, Anchor(0, 0)),
        )
        assertTrue("the probe move must be accepted", result is PlayResult.Accepted)
        return (result as PlayResult.Accepted).state
    }

    /** A campaign session shape the engine can produce, goals not met yet. */
    private fun campaignSlot(): SavedSession = SavedSession(
        mode = GameMode.CAMPAIGN,
        phase = GamePhase.PLAYING,
        endReason = EndReason.NONE,
        board = List(Board.SIZE) { ".".repeat(Board.SIZE) },
        seed = campaignSessionId(campaignVersion(), "L01"),
        dealState = 0L,
        tray = listOf(1, 7, 5),
        turn = 0L,
        points = 0L,
        streak = 0,
        campaign = SavedCampaign(
            levelId = "L01",
            contentVersion = campaignVersion(),
            trays = listOf(listOf(1, 7, 5), listOf(5, 5, 11)),
            goalLines = 1,
            goalGems = 0,
            batchIndex = 0,
            lines = 0,
            gems = 0,
            remainingGems = emptyList(),
        ),
    )

    /**
     * A hand-built v1 campaign document (the flat shape schema v1
     * carried): reproducible data for the migration test, mirroring the
     * L01 batch shape of the validator tests.
     */
    private fun v1CampaignText(): String = buildString {
        appendLine("schema_version=1")
        appendLine("rules_version=1")
        appendLine("mode=CAMPAIGN")
        appendLine("phase=PLAYING")
        appendLine("end_reason=NONE")
        appendLine("turn=0")
        appendLine("points=0")
        appendLine("streak=0")
        appendLine("board=" + List(Board.SIZE) { ".".repeat(Board.SIZE) }.joinToString("/"))
        appendLine("seed=12345")
        appendLine("deal_state=0")
        appendLine("tray=1,7,5")
        appendLine("level_id=L01")
        appendLine("content_version=1")
        appendLine("trays=1,7,5|5,5,11")
        appendLine("goal_lines=1")
        appendLine("goal_gems=0")
        appendLine("batch_index=0")
        appendLine("lines=0")
        appendLine("gems=0")
        appendLine("remaining_gems=-")
        appendLine("record=0")
        appendLine("unlocks=-")
    }

    /**
     * The content version the mirror tests use; [campaignSessionId]
     * derives the session identity from it (docs/tasks/T13.md).
     */
    private fun campaignVersion(): Int = 1

    /**
     * A minimal valid level in the shape the parser accepts (docs/T12):
     * an empty board, two batches and a one-line goal. The real L01 is
     * the reference of `GameViewModelCampaignTest`; here only the session
     * shape matters.
     */
    private fun referenceLevel(): CampaignLevel = CampaignLevel(
        id = "L01",
        chapter = 1,
        board = List(Board.SIZE) { ".".repeat(Board.SIZE) },
        trays = listOf(
            listOf(PieceId.of(1), PieceId.of(7), PieceId.of(5)),
            listOf(PieceId.of(5), PieceId.of(5), PieceId.of(11)),
        ),
        goalLines = 1,
        goalGems = 0,
    )
}