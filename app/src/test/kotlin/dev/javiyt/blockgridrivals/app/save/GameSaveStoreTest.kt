package dev.javiyt.blockgridrivals.app.save

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import dev.javiyt.blockgridrivals.app.LevelProgress
import dev.javiyt.blockgridrivals.engine.Anchor
import dev.javiyt.blockgridrivals.engine.Board
import dev.javiyt.blockgridrivals.engine.GamePhase
import dev.javiyt.blockgridrivals.engine.GameState
import dev.javiyt.blockgridrivals.engine.PlayAction
import dev.javiyt.blockgridrivals.engine.PlayResult
import dev.javiyt.blockgridrivals.engine.campaign.Campaign
import dev.javiyt.blockgridrivals.engine.campaign.CampaignLoadResult
import dev.javiyt.blockgridrivals.engine.campaign.parseCampaign
import dev.javiyt.blockgridrivals.engine.draw
import dev.javiyt.blockgridrivals.engine.newCampaignGame
import dev.javiyt.blockgridrivals.engine.newGame
import dev.javiyt.blockgridrivals.engine.play
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Store criteria of docs/tasks/T17.md (issue #17) against the real
 * DataStore file in a temporary directory — the sheet asks for the real
 * store over a temp dir, not a fake:
 *
 * - AC-1: a Free session at turn 3 with a renewed tray and a campaign
 *   terminal (L01 won with its recorded trace) come back identical, and
 *   the next draw from the restored generator matches.
 * - T18 (AC-4): the two mode slots coexist in one stored document and
 *   come back independently.
 * - AC-2: a truncated file loads as [LoadResult.Corrupted] and the caller
 *   can start clean; a future schema version loads as
 *   [LoadResult.FutureVersion] and blocks overwrites, byte-identical.
 * - T20 (AC-3): the daily stamp calendar rides the same document as the
 *   sessions, survives the round trip and a double open is idempotent;
 *   damaged stamps never reach the disk.
 * - AC-4/AC-5: absence, an unusable path and the save/load symmetry are
 *   distinct results; `save` never writes what `load` would reject.
 *
 * The campaign helpers duplicate the pattern of `CampaignJourneyTest`
 * (real packaged content, recorded traces) instead of modifying already
 * merged code (AGENTS.md: «Respect others' changes»).
 */
class GameSaveStoreTest {

    @Rule
    @JvmField
    val temporaryFolder: TemporaryFolder = TemporaryFolder()

    private fun newStore(): DataStoreGameSaveStore = DataStoreGameSaveStore(temporaryFolder.root)

    @Test
    fun `an empty directory reports absence and reading never creates the file`() {
        val store = newStore()

        assertEquals(LoadResult.Absent, runBlocking { store.load() })
        assertTrue(
            "reading a missing save must not create any file",
            temporaryFolder.root.listFiles()?.isEmpty() == true,
        )
    }

    @Test
    fun `a Free session at turn 3 survives save and load`() {
        val state = freeStateAtTurn3()
        val document = SaveDocument.fromEngine(
            state,
            unlocks = listOf(LevelProgress("L01", completed = true, bestScore = 16L)),
            record = 49L,
            preferences = mapOf(SaveSchema.PREF_SOUND to "true"),
        )

        val store = newStore()
        assertEquals(SaveOutcome.Saved, runBlocking { store.save(document) })

        val result = runBlocking { store.load() }
        assertTrue("expected Success but got $result", result is LoadResult.Success)
        val save = (result as LoadResult.Success).save

        // AC-1: the session comes back identical ...
        assertEquals(state, save.freeState)
        assertEquals(document, save.document)
        assertEquals(listOf(LevelProgress("L01", completed = true, bestScore = 16L)), save.unlocks)

        // ... and the next draw from the restored generator matches the
        // live one (piece and next state; docs/RULES.md dealing).
        assertEquals(draw(state.deal.state), draw(requireNotNull(save.freeState).deal.state))
    }

    @Test
    fun `both mode slots survive save and load`() {
        // T18 AC-4: one stored document carries a Free session and a
        // campaign session; neither destroys the other.
        val freeState = freeStateAtTurn3()
        val campaign = realCampaign()
        val campaignState = newCampaignGame(campaign.levels.first { it.id == "L01" }, campaign.version)
        val document = SaveDocument.fromEngine(freeState).copy(
            revision = 5L,
            campaignSession = SavedSession.fromEngine(campaignState),
        )

        val store = newStore()
        assertEquals(SaveOutcome.Saved, runBlocking { store.save(document) })

        val result = runBlocking { store.load() }
        assertTrue("expected Success but got $result", result is LoadResult.Success)
        val save = (result as LoadResult.Success).save
        assertEquals(document, save.document)
        assertEquals(freeState, save.freeState)
        assertEquals(campaignState, save.campaignState)
    }

    @Test
    fun `a campaign terminal survives save and load`() {
        // Win L01 with its recorded trace (content/solutions.json) and
        // persist the terminal state: AC-1 campaign case.
        val campaign = realCampaign()
        val level = campaign.levels.first { it.id == "L01" }
        var state = newCampaignGame(level, campaign.version)
        for (step in parseLevelTrace(solutionText(), "L01")) {
            val result = play(
                state,
                PlayAction(state.deal.seed, state.turn, step.slot, Anchor(step.row, step.column)),
            )
            assertTrue("the recorded L01 trace must be accepted: $result", result is PlayResult.Accepted)
            state = (result as PlayResult.Accepted).state
        }
        assertEquals(GamePhase.WON, state.phase)

        val document = SaveDocument.fromEngine(state, record = 14L)
        val store = newStore()
        assertEquals(SaveOutcome.Saved, runBlocking { store.save(document) })

        val result = runBlocking { store.load() }
        assertTrue("expected Success but got $result", result is LoadResult.Success)
        val save = (result as LoadResult.Success).save
        assertEquals(state, save.campaignState)
        assertEquals(state.campaign, save.campaignState?.campaign)
    }

    @Test
    fun `a truncated file is recoverable`() {
        // Write a real save with a first store; DataStore keeps the value
        // in memory, so the torn write must be replayed onto a file that no
        // DataStore instance has touched yet — exactly the process-restart
        // case after a crashed write.
        val store = newStore()
        assertEquals(SaveOutcome.Saved, runBlocking { store.save(SaveDocument.fromEngine(newGame(0L))) })

        val written = File(temporaryFolder.root, DataStoreGameSaveStore.FILE_NAME)
        assertTrue(written.isFile)
        val bytes = written.readBytes()
        val tornFolder = temporaryFolder.newFolder("torn")
        File(tornFolder, DataStoreGameSaveStore.FILE_NAME).writeBytes(bytes.copyOf(bytes.size / 2))

        // AC-2: the torn save loads as damaged data, never as an exception.
        val restarted = DataStoreGameSaveStore(tornFolder)
        val corrupted = runBlocking { restarted.load() }
        assertTrue("expected Corrupted but got $corrupted", corrupted is LoadResult.Corrupted)

        // The caller can start clean: the next save succeeds and loads.
        val fresh = SaveDocument.fromEngine(newGame(7L))
        assertEquals(SaveOutcome.Saved, runBlocking { restarted.save(fresh) })
        val result = runBlocking { restarted.load() }
        assertTrue("expected Success after recovery but got $result", result is LoadResult.Success)
        assertEquals(
            requireNotNull(fresh.freeSession).toEngine(),
            (result as LoadResult.Success).save.freeState,
        )
    }

    @Test
    fun `a future version is preserved and blocks overwrites`() {
        // Simulate a newer build: write the v5 fixture (the current
        // slot shape with a newer version; T20 bumped the format to v4,
        // so the future fixture is v5) into the store file through the
        // same DataStore instance (one instance per file).
        val file = File(temporaryFolder.root, DataStoreGameSaveStore.FILE_NAME)
        val dataStore = PreferenceDataStoreFactory.create(produceFile = { file })
        val store = DataStoreGameSaveStore(dataStore, file)
        runBlocking { dataStore.edit { it[DataStoreGameSaveStore.SAVE_KEY] = fixture("v5_future.txt") } }
        val bytesBefore = file.readBytes()

        val result = runBlocking { store.load() }
        assertEquals(LoadResult.FutureVersion(5), result)

        // AC-2: an older build must not clobber the newer file.
        val outcome = runBlocking { store.save(SaveDocument.fromEngine(newGame(0L))) }
        assertTrue("expected Rejected but got $outcome", outcome is SaveOutcome.Rejected)
        assertArrayEquals(
            "the future file must stay byte-identical",
            bytesBefore,
            file.readBytes(),
        )
    }

    @Test
    fun `an unusable path reports an IO error`() {
        // A regular file where the directory should be (AC-4 edge).
        val blocker = temporaryFolder.newFile("blocker")
        val store = DataStoreGameSaveStore(File(blocker, "saves"))

        assertTrue(runBlocking { store.load() } is LoadResult.IoError)
        assertTrue(
            runBlocking { store.save(SaveDocument.fromEngine(newGame(0L))) } is SaveOutcome.IoError,
        )
    }

    @Test
    fun `save refuses a document it would later reject`() {
        // Self-consistent store: nothing is written that load would refuse.
        val store = newStore()
        val bad = SaveDocument.fromEngine(newGame(0L)).copy(record = -1L)

        assertTrue(runBlocking { store.save(bad) } is SaveOutcome.Rejected)
        assertTrue(
            "a rejected document must not touch the disk",
            temporaryFolder.root.listFiles()?.isEmpty() == true,
        )
        assertEquals(LoadResult.Absent, runBlocking { store.load() })
    }

    @Test
    fun `stamps survive the round trip and a double reopen is idempotent`() {
        // T20 AC-3: the stamp calendar rides the same document as the
        // sessions, so a close right after the win loses nothing, and
        // reopening the same file twice yields the same stamps — the
        // union of a set with itself is itself.
        val store = newStore()
        val document = SaveDocument.fromEngine(freeStateAtTurn3())
            .copy(revision = 3L, stamps = listOf(0L, 5L, 20256L))
        assertEquals(SaveOutcome.Saved, runBlocking { store.save(document) })

        val first = runBlocking { store.load() }
        assertTrue("expected Success but got $first", first is LoadResult.Success)
        val firstSave = (first as LoadResult.Success).save
        assertEquals(listOf(0L, 5L, 20256L), firstSave.document.stamps)

        // A second open of the same file: the same document, no drift.
        val second = runBlocking { store.load() }
        assertTrue("expected Success but got $second", second is LoadResult.Success)
        val secondSave = (second as LoadResult.Success).save
        assertEquals(firstSave.document, secondSave.document)

        // The union of the two loads is the same stamps: re-saving the
        // merged view is accepted and stable.
        val union = (firstSave.document.stamps + secondSave.document.stamps).distinct().sorted()
        val merged = firstSave.document.copy(
            revision = firstSave.document.revision + 1L,
            stamps = union,
        )
        assertEquals(SaveOutcome.Saved, runBlocking { store.save(merged) })
        val third = runBlocking { store.load() }
        assertTrue("expected Success but got $third", third is LoadResult.Success)
        assertEquals(union, (third as LoadResult.Success).save.document.stamps)

        // Damaged stamps never reach the disk: the store validates
        // before writing, and the good document survives the rejection.
        val damaged = merged.copy(stamps = listOf(5L, 0L))
        assertTrue(
            "descending stamps must be Rejected",
            runBlocking { store.save(damaged) } is SaveOutcome.Rejected,
        )
        val fourth = runBlocking { store.load() }
        assertTrue("expected Success but got $fourth", fourth is LoadResult.Success)
        assertEquals(union, (fourth as LoadResult.Success).save.document.stamps)
    }

    /**
     * A real Free session from seed 0 after three accepted moves, one per
     * tray slot; the third move renews the tray from the generator
     * (reproducible data, the same route as the ViewModel regressions).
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

    /** Reads a fixture from the test resources. */
    private fun fixture(name: String): String {
        val stream = javaClass.getResourceAsStream("/saves/$name")
            ?: throw IllegalStateException("missing test fixture saves/$name")
        return stream.bufferedReader().use { it.readText() }
    }

    /** One action of a recorded solution trace: slot and anchor. */
    private data class Step(val slot: Int, val row: Int, val column: Int)

    private fun realCampaign(): Campaign {
        val result = parseCampaign(contentFileText("content/campaign.json"))
        assertTrue("expected Success but got $result", result is CampaignLoadResult.Success)
        return (result as CampaignLoadResult.Success).campaign
    }

    private fun solutionText(): String = contentFileText("content/solutions.json")

    /**
     * Reads [relativePath] under the repository root by walking up from
     * the working directory (pattern of `CampaignJourneyTest`).
     */
    private fun contentFileText(relativePath: String): String {
        val workingDir = System.getProperty("user.dir")
        require(workingDir != null) { "the JVM does not define user.dir" }
        var dir: File? = File(workingDir)
        while (dir != null) {
            val candidate = File(dir, relativePath)
            if (candidate.isFile) return candidate.readText()
            dir = dir.parentFile
        }
        throw IllegalStateException("$relativePath not found from the working directory $workingDir")
    }

    /**
     * Extracts the trace of [levelId] from content/solutions.json — a
     * local copy of the scanner of `CampaignJourneyTest`, duplicated
     * instead of modifying already merged code.
     */
    private fun parseLevelTrace(text: String, levelId: String): List<Step> {
        val keyIndex = text.indexOf("\"$levelId\"")
        require(keyIndex >= 0) { "solutions.json has no trace for $levelId" }
        var i = text.indexOf('[', keyIndex)
        require(i >= 0) { "solutions.json: no trace array for $levelId" }
        i++
        val steps = mutableListOf<Step>()
        while (true) {
            while (i < text.length && (text[i].isWhitespace() || text[i] == ',')) i++
            require(i < text.length) { "solutions.json: unterminated trace for $levelId" }
            if (text[i] == ']') {
                i++
                break
            }
            require(text[i] == '[') {
                "solutions.json: expected an action array for $levelId but found '${text[i]}'"
            }
            i++
            val numbers = mutableListOf<Int>()
            while (true) {
                while (i < text.length && text[i].isWhitespace()) i++
                val start = i
                if (i < text.length && text[i] == '-') i++
                while (i < text.length && text[i].isDigit()) i++
                require(i > start) { "solutions.json: expected a number in an action of $levelId" }
                numbers += text.substring(start, i).toInt()
                while (i < text.length && text[i].isWhitespace()) i++
                if (i < text.length && text[i] == ',') {
                    i++
                } else {
                    break
                }
            }
            while (i < text.length && text[i].isWhitespace()) i++
            require(text.getOrNull(i) == ']') {
                "solutions.json: expected the closing bracket of an action of $levelId"
            }
            i++
            require(numbers.size == 3) {
                "the action $numbers of $levelId has ${numbers.size} numbers, expected 3"
            }
            steps += Step(numbers[0], numbers[1], numbers[2])
        }
        return steps
    }
}