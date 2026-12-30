package dev.javiyt.blockgridrivals.app

import android.media.AudioManager
import android.media.ToneGenerator
import dev.javiyt.blockgridrivals.app.save.SaveSchema
import dev.javiyt.blockgridrivals.engine.Cell

/**
 * The four independent feedback switches of the settings screen
 * (docs/tasks/T24.md, issue #24): visual effects, sound, vibration and
 * reduced motion. Each switch is independent (AC-3): turning one off
 * never changes the behaviour of the others, and with all of them off
 * the game plays exactly the same, without audio nor vibration
 * (AC-2).
 */
enum class FeedbackSetting {
    /** The visual feedback of the board: flash and points indicator. */
    EFFECTS,

    /** The short tones of placing and clearing (AC-2: «without audio»). */
    SOUND,

    /** The haptic response of the system on accepted placements. */
    VIBRATION,

    /** The instant visual alternative: no animation, points kept (AC-2). */
    REDUCED_MOTION,
}

/**
 * The user's feedback preferences (docs/tasks/T24.md): document-level
 * data persisted as optional boolean keys of the save document
 * ([SaveSchema.PREFERENCE_KEYS]). The defaults favour the full
 * experience (effects, sound and vibration on, reduced motion off);
 * a document that predates T24 carries no keys and keeps the defaults,
 * so v1–v4 documents stay valid without a schema bump — the parser
 * never version-gates preferences.
 *
 * Pure data (docs/ARCHITECTURE.md): the mapping to and from the
 * preferences map is a function, never a side effect, and the game
 * never depends on the store to read or apply the switches (AC-2).
 */
data class FeedbackSettings(
    val effects: Boolean = true,
    val sound: Boolean = true,
    val vibration: Boolean = true,
    val reducedMotion: Boolean = false,
) {

    /** Returns a copy with [setting] flipped to [enabled] (AC-3). */
    fun with(setting: FeedbackSetting, enabled: Boolean): FeedbackSettings = when (setting) {
        FeedbackSetting.EFFECTS -> copy(effects = enabled)
        FeedbackSetting.SOUND -> copy(sound = enabled)
        FeedbackSetting.VIBRATION -> copy(vibration = enabled)
        FeedbackSetting.REDUCED_MOTION -> copy(reducedMotion = enabled)
    }

    /** The preferences map of this settings value; all four keys. */
    fun toPreferences(): Map<String, String> = mapOf(
        SaveSchema.PREF_EFFECTS to effects.toString(),
        SaveSchema.PREF_SOUND to sound.toString(),
        SaveSchema.PREF_VIBRATION to vibration.toString(),
        SaveSchema.PREF_REDUCED_MOTION to reducedMotion.toString(),
    )

    companion object {

        /**
         * Reads the settings from the preferences of a document
         * (docs/tasks/T24.md): an absent key keeps its default, so a
         * v1–v4 document without feedback keys loads with the default
         * experience. The validator already rejected non-boolean
         * values, so only `"true"` and `"false"` arrive here.
         */
        fun fromPreferences(preferences: Map<String, String>): FeedbackSettings =
            FeedbackSettings(
                effects = preferences[SaveSchema.PREF_EFFECTS] != "false",
                sound = preferences[SaveSchema.PREF_SOUND] != "false",
                vibration = preferences[SaveSchema.PREF_VIBRATION] != "false",
                reducedMotion = preferences[SaveSchema.PREF_REDUCED_MOTION] == "true",
            )
    }
}

/**
 * The transient feedback event of an accepted move
 * (docs/tasks/T24.md, AC-1): the visual delta of the move
 * ([dev.javiyt.blockgridrivals.engine.MoveDelta]) the board renders
 * once — a brief flash over the cleared union and a points indicator.
 *
 * It is view state like the selection and the rejection: it lives in
 * [GameRoot], is never stored in the stable state nor persisted
 * (docs/ARCHITECTURE.md), and it is cleared on `ON_STOP` and on a
 * restart so a pause nor a reset never replays it (AC-1). [id] is the
 * turn of the move that produced it: the identity that keys the
 * animations, so a recomposition keeps the key and never restarts nor
 * duplicates the effect, and a new accepted move replaces the previous
 * event (AC-1: «a single cleanup response»; AC-3: fast play leaves no
 * residues).
 */
data class ClearFeedback(
    /** Identity of the event: the turn of the move (never reused). */
    val id: Int,

    /** The union of the cells the move cleared (the flash covers it). */
    val clearedCells: Set<Cell>,

    /** The points the move earned (the indicator reads it). */
    val points: Long,

    /** The number of lines the move completed. */
    val lines: Int,
)

/** Duration of the clear flash in milliseconds: brief, never blocks. */
const val CLEAR_FLASH_MS: Long = 250L

/** Duration of the points indicator in milliseconds: readable window. */
const val POINTS_INDICATOR_MS: Long = 700L

/**
 * The audio channel of the feedback (docs/tasks/T24.md, point 2):
 * short original non-musical tones for placing and clearing. No audio
 * assets, no permissions and no external services (the issue's
 * out-of-scope list). [release] frees the system resources when the
 * owner is destroyed (AC-6) and is safe to call more than once.
 */
interface GameSound {

    /** The short tone of an accepted placement without lines. */
    fun playPlace()

    /** The short tone of an accepted placement that clears lines. */
    fun playClear()

    /** Frees the underlying resources; idempotent (AC-6). */
    fun release()
}

/** The soundless implementation: the sound switch disables audio (AC-2). */
object NoGameSound : GameSound {
    override fun playPlace() = Unit
    override fun playClear() = Unit
    override fun release() = Unit
}

/**
 * The production implementation (docs/tasks/T24.md, point 2): the
 * system [ToneGenerator] with its short beeps — original, non-musical
 * tones, no assets and no permissions, and the system settings
 * (volume, silent mode) are respected by the platform stream. The
 * generator is created defensively (its constructor can fail on some
 * devices) and a null generator turns every call into a no-op, so the
 * game never depends on the audio hardware (AC-2). [release] is
 * idempotent and the instance is released by the Activity on exit
 * (AC-6).
 */
class ToneGameSound : GameSound {

    private var generator: ToneGenerator? = runCatching {
        ToneGenerator(AudioManager.STREAM_MUSIC, VOLUME_PERCENT)
    }.getOrNull()

    override fun playPlace() {
        generator?.startTone(ToneGenerator.TONE_PROP_BEEP)
    }

    override fun playClear() {
        generator?.startTone(ToneGenerator.TONE_PROP_BEEP2)
    }

    override fun release() {
        generator?.release()
        generator = null
    }

    private companion object {

        /** Comfortable volume for the short beeps (0..100). */
        const val VOLUME_PERCENT = 40
    }
}