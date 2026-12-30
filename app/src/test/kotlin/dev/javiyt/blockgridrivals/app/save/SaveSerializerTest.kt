package dev.javiyt.blockgridrivals.app.save

import dev.javiyt.blockgridrivals.app.LevelProgress
import dev.javiyt.blockgridrivals.engine.Anchor
import dev.javiyt.blockgridrivals.engine.Board
import dev.javiyt.blockgridrivals.engine.GameState
import dev.javiyt.blockgridrivals.engine.PlayAction
import dev.javiyt.blockgridrivals.engine.PlayResult
import dev.javiyt.blockgridrivals.engine.draw
import dev.javiyt.blockgridrivals.engine.newGame
import dev.javiyt.blockgridrivals.engine.play
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Codec criteria of docs/tasks/T17.md (issue #17) and docs/tasks/T18.md
 * (issue #18), pure JVM with no Android classes (AGENTS.md: tests run
 * where they are verifiable):
 *
 * - AC-1 at the text level: a Free session at turn 3 with a renewed tray
 *   round-trips through the format and the restored generator state
 *   produces the same next draw (docs/RULES.md: the batch order A, B, C
 *   and the LCG are the contract).
 * - AC-3: the document types carry only game data; a field whitelist
 *   fails the build if a transient UI field ever joins the model.
 * - The sheet's «readable example kept in tests»: the fixture
 *   `saves/v1_free_midgame.txt` parses (migrating to schema v2),
 *   validates and round-trips. The migration semantics themselves
 *   (slots, revision, record/unlocks) are the document-model criteria
 *   of `SaveDocumentV2Test`.
 * - T18 (AC-4): the codec emits and reads the two mode slots and the
 *   revision, and rejects the flat v1 session keys mixed with the v2
 *   slot keys (and the other way round).
 * - Malformed and truncated text is [ParseResult.Invalid], never an
 *   exception; a future schema version parses as data and is classified
 *   by [SaveValidator] instead.
 */
class SaveSerializerTest {

    @Test
    fun `a Free session at turn 3 with a renewed tray round-trips and the next draw matches`() {
        val state = freeStateAtTurn3()
        val document = SaveDocument.fromEngine(state)

        val parsed = SaveSerializer.parse(SaveSerializer.serialize(document))
        assertTrue("expected Success but got $parsed", parsed is ParseResult.Success)

        val restored = requireNotNull((parsed as ParseResult.Success).document.freeSession).toEngine()
        assertEquals(state, restored)

        // The restored generator state is the same LCG state, so the next
        // draw (piece and next state) matches the live one exactly.
        assertEquals(draw(state.deal.state), draw(restored.deal.state))
    }

    @Test
    fun `serialization is deterministic`() {
        val document = SaveDocument.fromEngine(freeStateAtTurn3())
        assertEquals(
            "the same document must always produce the same bytes",
            SaveSerializer.serialize(document),
            SaveSerializer.serialize(document),
        )
    }

    @Test
    fun `record unlocks and preferences survive the round trip`() {
        val document = SaveDocument.fromEngine(
            newGame(0L),
            unlocks = listOf(
                LevelProgress("L01", completed = true, bestScore = 16L),
                LevelProgress("L02", completed = false, bestScore = 0L),
            ),
            record = 57L,
            // T24 (docs/tasks/T24.md): the four feedback preferences
            // ride the v4 shape without a version bump — the round trip
            // must keep every key and value untouched.
            preferences = mapOf(
                SaveSchema.PREF_SOUND to "true",
                SaveSchema.PREF_EFFECTS to "false",
                SaveSchema.PREF_VIBRATION to "true",
                SaveSchema.PREF_REDUCED_MOTION to "true",
            ),
        )

        val parsed = SaveSerializer.parse(SaveSerializer.serialize(document))
        assertTrue("expected Success but got $parsed", parsed is ParseResult.Success)
        assertEquals(document, (parsed as ParseResult.Success).document)
    }

    @Test
    fun `the document types carry no transient UI data`() {
        // AC-3 of T17: the save type holds game data only. The whitelist
        // doubles as a guard: adding a field to any of these classes
        // fails here until the format and the sheet are updated. The
        // v2 shape (T18) replaces `session` with the two mode slots and
        // adds the write revision; the v3 shape (T19) adds the daily
        // slot with its challenge date and mirror indicator; the v4
        // shape (T20) adds the shared stamp calendar.
        val allowed = mapOf(
            SaveDocument::class.java to setOf(
                "schemaVersion", "rulesVersion", "revision",
                "freeSession", "campaignSession", "dailySession", "unlocks", "record",
                "stamps", "preferences",
            ),
            SavedSession::class.java to setOf(
                "mode", "phase", "endReason", "board", "seed", "dealState",
                "tray", "turn", "points", "streak", "campaign",
                "challengeDate", "mirrored",
            ),
            SavedCampaign::class.java to setOf(
                "levelId", "contentVersion", "trays", "goalLines", "goalGems",
                "batchIndex", "lines", "gems", "remainingGems",
            ),
            SavedLevelProgress::class.java to setOf("levelId", "completed", "bestScore"),
        )
        allowed.forEach { (type, fields) ->
            val actual = type.declaredFields
                // `$stable` is a synthetic field of every data class and
                // `Companion` the companion object holder: neither is a
                // persisted field.
                .filter { it.name != "Companion" && !it.name.startsWith("$") }
                .map { it.name }
                .toSet()
            assertEquals(
                "fields of ${type.simpleName} changed; update the whitelist (docs/tasks/T18.md D1)",
                fields,
                actual,
            )
        }
    }

    @Test
    fun `malformed or truncated text is invalid with a reason`() {
        val valid = SaveSerializer.serialize(SaveDocument.fromEngine(newGame(0L)))
        val boardLine = "board=" + valid.substringAfter("board=").substringBefore("\n")
        val invalid = listOf(
            "empty document" to "",
            "garbage" to "this is not a save file",
            "truncated" to valid.substring(0, valid.length / 2),
            // The version gate is relative to the supported schema: the
            // fixture-free documents below carry whatever version the
            // current writer emits (T20 bumped it to v4), so the edits
            // are computed from SaveSchema, never hardcoded.
            "missing schema version" to
                valid.replace("schema_version=${SaveSchema.SUPPORTED_SCHEMA_VERSION}\n", ""),
            "non-integer schema version" to valid.replace(
                "schema_version=${SaveSchema.SUPPORTED_SCHEMA_VERSION}",
                "schema_version=one",
            ),
            "unknown key" to "$valid\nbogus_key=1",
            "duplicate key" to "$valid\nrecord=99",
            "unknown preference" to "$valid\npref.mood=happy",
            "board with a wrong row count" to valid.replace(boardLine, "board=X......./X......."),
        )

        invalid.forEach { (name, text) ->
            val result = SaveSerializer.parse(text)
            assertTrue("$name must be Invalid but got $result", result is ParseResult.Invalid)
        }

        // A board row of the wrong size is malformed too.
        assertTrue(
            "a malformed board row must be Invalid",
            SaveSerializer.parse(valid.replace(boardLine, "board=X.XXX.../X")) is ParseResult.Invalid,
        )
        // An invalid board symbol is malformed too.
        assertTrue(
            "an invalid board symbol must be Invalid",
            SaveSerializer.parse(valid.replace(boardLine, "board=X.XXX.../O.......")) is ParseResult.Invalid,
        )
    }

    @Test
    fun `the readable fixture parses validates and round-trips`() {
        val text = fixture("v1_free_midgame.txt")

        val parsed = SaveSerializer.parse(text)
        assertTrue("expected Success but got $parsed", parsed is ParseResult.Success)
        val document = (parsed as ParseResult.Success).document

        // The readable example is a valid document, not just parsable text.
        assertTrue(
            "the fixture must be a valid save",
            SaveValidator.validate(document) is SaveValidation.Success,
        )

        val again = SaveSerializer.parse(SaveSerializer.serialize(document))
        assertTrue("expected Success but got $again", again is ParseResult.Success)
        assertEquals(document, (again as ParseResult.Success).document)
    }

    @Test
    fun `flat session keys and slot keys are rejected by the wrong schema`() {
        val v2 = SaveSerializer.serialize(SaveDocument.fromEngine(newGame(0L)))
        val v1 = fixture("v1_free_midgame.txt")

        val rejected = listOf(
            // A v2 document rejects the flat v1 session keys.
            "flat key in v2" to "$v2\nmode=FREE",
            "flat campaign key in v2" to "$v2\nlevel_id=L01",
            // A v1 document rejects the v2 additions.
            "revision in v1" to "$v1\nrevision=0",
            "slot key in v1" to "$v1\nfree.mode=FREE",
        )
        rejected.forEach { (name, text) ->
            val result = SaveSerializer.parse(text)
            assertTrue("$name must be Invalid but got $result", result is ParseResult.Invalid)
        }
    }

    @Test
    fun `an incomplete or inconsistent slot is invalid`() {
        val invalid = listOf(
            // A slot whose keys are present must carry every session key.
            "slot without mode" to """
                schema_version=2
                rules_version=1
                revision=0
                free.phase=PLAYING
                unlocks=-
                record=0
            """.trimIndent(),
            // A Free slot must not carry campaign keys.
            "free slot with campaign keys" to """
                schema_version=2
                rules_version=1
                revision=0
                free.mode=FREE
                free.phase=PLAYING
                free.end_reason=NONE
                free.turn=0
                free.points=0
                free.streak=0
                free.board=........../........../........../........../........../........../........../........
                free.seed=0
                free.deal_state=0
                free.tray=1,2,3
                free.level_id=L01
                unlocks=-
                record=0
            """.trimIndent(),
            // The revision is a non-negative counter.
            "negative revision" to """
                schema_version=2
                rules_version=1
                revision=-1
                unlocks=-
                record=0
            """.trimIndent(),
        )
        invalid.forEach { (name, text) ->
            val result = SaveSerializer.parse(text)
            assertTrue("$name must be Invalid but got $result", result is ParseResult.Invalid)
        }
    }

    /** Reads a fixture from the test resources. */
    private fun fixture(name: String): String {
        val stream = javaClass.getResourceAsStream("/saves/$name")
            ?: throw IllegalStateException("missing test fixture saves/$name")
        return stream.bufferedReader().use { it.readText() }
    }

    /**
     * A real Free session from [seed] after three accepted moves, one per
     * tray slot: the third move spends the last slot, so the engine
     * replenishes the tray from the generator (reproducible data, the
     * same route the ViewModel tests use).
     */
    private fun freeStateAtTurn3(seed: Long = 0L): GameState {
        var state = newGame(seed)
        for (slot in 0 until 3) {
            state = firstAccepted(state, slot)
        }
        assertEquals(3L, state.turn)
        assertFalse("the tray must be renewed after three moves", state.deal.tray.isEmpty)
        return state
    }

    private fun firstAccepted(state: GameState, slot: Int): GameState {
        for (row in 0 until Board.SIZE) {
            for (column in 0 until Board.SIZE) {
                val result = play(
                    state,
                    PlayAction(state.deal.seed, state.turn, slot, Anchor(row, column)),
                )
                if (result is PlayResult.Accepted) return result.state
            }
        }
        throw AssertionError("no accepted move for slot $slot")
    }
}