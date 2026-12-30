package dev.javiyt.blockgridrivals.app

import android.content.Context
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import java.io.File
import java.io.IOException
import kotlinx.coroutines.flow.first

/**
 * Persistence boundary of the single tutorial record (docs/tasks/T22.md,
 * point 3: «Record only whether the tutorial was already offered»).
 *
 * The tutorial persists exactly one boolean — whether it was already
 * offered — and nothing else: no session, no score, no selection
 * (docs/ARCHITECTURE.md: dialogs, animations and selections are never
 * stored). The flag lives in its own preferences file, separate from
 * the game save document, so the save schema version and the preference
 * whitelist of `save/SaveSchema.kt` are never touched (docs/tasks/T22.md,
 * AC-3: skipping or completing preserves mode, game, record, map and
 * stamps).
 *
 * Recording is idempotent: marking an already-offered tutorial changes
 * nothing, so the view can fire it once per open without duplicating.
 * Reading a damaged file reports «not offered» (fail-open): the flag
 * only records, it never gates behaviour — the Home entry is permanent
 * (docs/tasks/T22.md, out of scope: no forced offer).
 */
interface TutorialOfferStore {

    /** True when the tutorial was already offered; false on a missing or damaged file. */
    suspend fun isOffered(): Boolean

    /** Records that the tutorial was offered; idempotent. */
    suspend fun markOffered()
}

/**
 * File-backed [TutorialOfferStore] over typed preferences DataStore,
 * the same pattern as [dev.javiyt.blockgridrivals.app.save.DataStoreGameSaveStore]:
 * one boolean key in a dedicated preferences file
 * (`tutorial_offer.preferences_pb`), never inside the save document.
 *
 * DataStore forbids two live instances per file and the Activity is
 * recreated on rotation, so production code must obtain the store
 * through [shared]; the public constructor takes the directory so tests
 * can drive one instance against a temporary folder.
 *
 * A damaged file is replaced with empty preferences by the corruption
 * handler and reported as [isOffered] `false` (fail-open); an IO error
 * is treated the same way — the record never blocks the tutorial.
 */
class DataStoreTutorialOfferStore(directory: File) : TutorialOfferStore {

    private val file = File(directory, FILE_NAME)

    private val dataStore = PreferenceDataStoreFactory.create(
        corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
        produceFile = { file },
    )

    override suspend fun isOffered(): Boolean = try {
        dataStore.data.first()[OFFERED_KEY] ?: false
    } catch (io: IOException) {
        // The record never blocks the tutorial: fail open.
        false
    }

    override suspend fun markOffered() {
        try {
            dataStore.edit { preferences ->
                preferences[OFFERED_KEY] = true
            }
        } catch (io: IOException) {
            // A failed record is lost, not retried: one boolean, no
            // consequence for the game (docs/tasks/T22.md, AC-3).
        }
    }

    companion object {

        /** Name of the DataStore file; DataStore requires the pb extension. */
        const val FILE_NAME: String = "tutorial_offer.preferences_pb"

        /** Preferences key carrying the single «already offered» boolean. */
        val OFFERED_KEY: Preferences.Key<Boolean> = booleanPreferencesKey("tutorial_offered")

        @Volatile
        private var shared: TutorialOfferStore? = null

        /**
         * Process-wide single instance over the app private directory.
         * DataStore forbids two live instances per file, and the Activity
         * is recreated on rotation, so the instance outlives it — the
         * [shared] pattern of [dev.javiyt.blockgridrivals.app.save.DataStoreGameSaveStore].
         */
        fun shared(context: Context): TutorialOfferStore = synchronized(this) {
            shared ?: DataStoreTutorialOfferStore(context.filesDir).also { shared = it }
        }
    }
}