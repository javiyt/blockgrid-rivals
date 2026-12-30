package dev.javiyt.blockgridrivals.app.save

import android.content.Context
import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import java.io.File
import java.io.IOException
import kotlinx.coroutines.flow.first

/**
 * Result of [GameSaveStore.load]: one class per outcome of the T17 sheet.
 *
 * `Absent` and `Corrupted` are distinct (a missing file is not damage),
 * `IoError` covers paths the store cannot use, and `FutureVersion` is a
 * document from a newer build: never corruption, never overwritten (AC-2).
 */
sealed class LoadResult {
    data class Success(val save: ValidatedSave) : LoadResult()
    data object Absent : LoadResult()
    data class Corrupted(val reason: String) : LoadResult()
    data class IoError(val cause: Throwable) : LoadResult()
    data class FutureVersion(val storedVersion: Int) : LoadResult()
}

/** Result of [GameSaveStore.save]. */
sealed class SaveOutcome {
    data object Saved : SaveOutcome()

    /** The document would be rejected on read; the file is left untouched. */
    data class Rejected(val reason: String) : SaveOutcome()

    /** The filesystem refused the write (unusable path, disk failure). */
    data class IoError(val cause: Throwable) : SaveOutcome()
}

/**
 * Persistence boundary of the app (docs/ARCHITECTURE.md: «Private
 * persistence via typed DataStore and versioned serializer»). T17 defines
 * the store and its validation; T18 connects the save triggers.
 *
 * The interface is intentionally small so the JVM tests can exercise the
 * real [DataStoreGameSaveStore] against a temporary directory and a fake
 * can stand in for anything above it.
 */
interface GameSaveStore {
    suspend fun save(document: SaveDocument): SaveOutcome
    suspend fun load(): LoadResult
}

/**
 * File-backed [GameSaveStore] over typed preferences DataStore
 * (docs/tasks/T17.md, docs/ARCHITECTURE.md).
 *
 * Design notes, verified against the DataStore 1.1.1 sources:
 *
 * - The save document travels as a single preferences string; the schema
 *   version lives inside the document, next to the rules version, as
 *   docs/ARCHITECTURE.md requires.
 * - Reading a missing file never creates it, so absence is reported before
 *   any DataStore access; the file is only touched on write.
 * - A damaged file (truncated write, torn page) is replaced by the
 *   corruption handler with empty preferences and classified as
 *   [LoadResult.Corrupted]; the caller can start clean and the next save
 *   succeeds, which is the «recoverable result» AC-2 asks for.
 * - A future schema version blocks overwrites: [save] reads the stored
 *   version first and returns [SaveOutcome.Rejected] without writing, so
 *   the newer file survives untouched.
 * - [save] validates the document with [SaveValidator] before writing:
 *   the store never writes what it would later refuse to read.
 *
 * DataStore forbids two live instances over the same file, so production
 * code must obtain the store through [shared]; the secondary constructor
 * exists for tests that drive one instance directly.
 */
class DataStoreGameSaveStore : GameSaveStore {

    private val directory: File
    private val file: File
    private val dataStore: DataStore<Preferences>

    /** Production constructor: the save file lives inside [directory]. */
    constructor(directory: File) {
        this.directory = directory
        this.file = File(directory, FILE_NAME)
        this.dataStore = PreferenceDataStoreFactory.create(
            corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
            produceFile = { file },
        )
    }

    /** Test seam: an already-created DataStore over [file] (same module). */
    internal constructor(dataStore: DataStore<Preferences>, file: File) {
        this.directory = file.parentFile ?: File(".")
        this.file = file
        this.dataStore = dataStore
    }

    override suspend fun load(): LoadResult {
        unusableDirectory()?.let { return LoadResult.IoError(it) }
        return try {
            if (!file.exists()) {
                // DataStore reads of a missing file do not create it
                // (verified in the 1.1.1 FileStorage sources); report
                // absence instead of touching the disk (sheet point 2).
                return LoadResult.Absent
            }
            val text = dataStore.data.first()[SAVE_KEY]
                ?: return LoadResult.Corrupted(
                    "the save file is damaged: it carries no readable $SAVE_KEY document",
                )
            when (val parsed = SaveSerializer.parse(text)) {
                is ParseResult.Invalid -> LoadResult.Corrupted(parsed.reason)
                is ParseResult.Success ->
                    when (val validation = SaveValidator.validate(parsed.document)) {
                        is SaveValidation.Success -> LoadResult.Success(validation.save)
                        is SaveValidation.Corrupted -> LoadResult.Corrupted(validation.reason)
                        is SaveValidation.FutureVersion ->
                            LoadResult.FutureVersion(validation.storedVersion)
                    }
            }
        } catch (corruption: CorruptionException) {
            // The corruption handler replaced the damaged file; report it
            // as damaged data rather than propagating the exception.
            LoadResult.Corrupted("the save file was damaged: ${corruption.message}")
        } catch (io: IOException) {
            LoadResult.IoError(io)
        }
    }

    override suspend fun save(document: SaveDocument): SaveOutcome {
        // Never write what a later load would reject (self-consistent store).
        when (val validation = SaveValidator.validate(document)) {
            is SaveValidation.Success -> Unit
            is SaveValidation.Corrupted ->
                return SaveOutcome.Rejected("invalid document: ${validation.reason}")

            is SaveValidation.FutureVersion ->
                return SaveOutcome.Rejected(
                    "document schema version ${validation.storedVersion} is newer than " +
                        "supported ${SaveSchema.SUPPORTED_SCHEMA_VERSION}",
                )
        }
        unusableDirectory()?.let { return SaveOutcome.IoError(it) }
        return try {
            if (file.exists()) {
                // Read the stored version first: a future schema blocks the
                // write and leaves the file byte-identical (AC-2).
                val stored = dataStore.data.first()[SAVE_KEY]
                if (stored != null) {
                    val parsed = SaveSerializer.parse(stored)
                    if (parsed is ParseResult.Success &&
                        parsed.document.schemaVersion > SaveSchema.SUPPORTED_SCHEMA_VERSION
                    ) {
                        return SaveOutcome.Rejected(
                            "stored schema version ${parsed.document.schemaVersion} is newer " +
                                "than supported ${SaveSchema.SUPPORTED_SCHEMA_VERSION}; " +
                                "the file is preserved",
                        )
                    }
                }
            }
            dataStore.edit { preferences ->
                preferences[SAVE_KEY] = SaveSerializer.serialize(document)
            }
            SaveOutcome.Saved
        } catch (io: IOException) {
            SaveOutcome.IoError(io)
        }
    }

    /**
     * Non-null when the save path cannot hold the file: any existing
     * ancestor of the directory that is a regular file. A missing
     * directory is left to the filesystem (reads report
     * [LoadResult.Absent], writes fail with an [IOException] mapped to
     * [SaveOutcome.IoError]).
     */
    private fun unusableDirectory(): Throwable? {
        var ancestor: File? = directory
        while (ancestor != null) {
            if (ancestor.exists() && !ancestor.isDirectory) {
                return IllegalArgumentException(
                    "the save path ${directory.absolutePath} crosses the file " +
                        ancestor.absolutePath,
                )
            }
            ancestor = ancestor.parentFile
        }
        return null
    }

    companion object {

        /** Name of the DataStore file; DataStore requires the pb extension. */
        const val FILE_NAME: String = "game_save.preferences_pb"

        /** Preferences key carrying the serialized save document. */
        val SAVE_KEY: Preferences.Key<String> = stringPreferencesKey("save_document")

        @Volatile
        private var shared: GameSaveStore? = null

        /**
         * Process-wide single instance over the app private directory.
         * DataStore forbids two live instances per file, and the Activity
         * is recreated on rotation, so the instance outlives it
         * (docs/tasks/T17.md integration point).
         */
        fun shared(context: Context): GameSaveStore = synchronized(this) {
            shared ?: DataStoreGameSaveStore(context.filesDir).also { shared = it }
        }
    }
}