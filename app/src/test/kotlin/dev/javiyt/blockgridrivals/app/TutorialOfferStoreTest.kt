package dev.javiyt.blockgridrivals.app

import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The single tutorial record of docs/tasks/T22.md (point 3: «Record
 * only whether the tutorial was already offered») against the real
 * DataStore file in a temporary directory — the pattern of
 * `GameSaveStoreTest` (the real store, not a fake):
 *
 * - A missing file reports «not offered» (AC-7: the flag only records,
 *   it never gates behaviour — the Home entry is permanent).
 * - Marking records the single boolean and is idempotent: a rotation
 *   or a re-entry records nothing new.
 * - The record lives in its own dedicated preferences file, never in
 *   the save document: the save schema and its whitelist are untouched
 *   (AC-3: skipping or completing preserves mode, game, record, map
 *   and stamps).
 * - A damaged file fails open: the flag never blocks the tutorial.
 */
class TutorialOfferStoreTest {

    @Rule
    @JvmField
    val temporaryFolder: TemporaryFolder = TemporaryFolder()

    private fun newStore(): DataStoreTutorialOfferStore =
        DataStoreTutorialOfferStore(temporaryFolder.root)

    @Test
    fun `a missing file reports not offered`() = runBlocking {
        val store = newStore()
        assertFalse(store.isOffered())
    }

    @Test
    fun `marking records the single boolean and is idempotent`() = runBlocking {
        val store = newStore()

        store.markOffered()
        assertTrue(store.isOffered())

        // A rotation or a re-entry records nothing new (AC-7): the
        // store stays offered.
        store.markOffered()
        assertTrue(store.isOffered())

        // Exactly one file in the directory: the dedicated preferences
        // file, never the save document (AC-3).
        val files = temporaryFolder.root.listFiles()?.map { it.name } ?: emptyList()
        assertEquals(listOf(DataStoreTutorialOfferStore.FILE_NAME), files)
        assertFalse(
            "the save document must never be touched by the tutorial",
            File(temporaryFolder.root, "game_save.preferences_pb").exists(),
        )
    }

    @Test
    fun `a damaged file fails open and records again`() = runBlocking {
        // Corrupt the preferences file before the store reads it: the
        // corruption handler replaces it and the flag reports «not
        // offered» — the record never blocks the tutorial.
        File(temporaryFolder.root, DataStoreTutorialOfferStore.FILE_NAME)
            .writeText("not a preferences file")

        val store = newStore()
        assertFalse("a damaged record must fail open", store.isOffered())

        // The store still records after the damage.
        store.markOffered()
        assertTrue(store.isOffered())
    }

    @Test
    fun `the record is the documented dedicated preferences file`() {
        assertEquals("tutorial_offer.preferences_pb", DataStoreTutorialOfferStore.FILE_NAME)
        assertEquals("tutorial_offered", DataStoreTutorialOfferStore.OFFERED_KEY.name)
    }
}