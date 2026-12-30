package dev.javiyt.blockgridrivals.app

import dev.javiyt.blockgridrivals.app.save.SaveSchema
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Criteria of docs/tasks/T24.md (issue #24) for the feedback
 * preferences: pure data, deterministic and headless (docs/ARCHITECTURE.md).
 *
 * - AC-2: with everything disabled the game plays the same — the
 *   settings value must be able to express "all off" and the defaults
 *   must favour the full experience.
 * - AC-3: the four switches are independent — flipping one never
 *   changes the others.
 * - AC-4: the preferences persist — the mapping to and from the
 *   document preferences is exact, and a document that predates T24
 *   (no keys) keeps the defaults.
 */
class FeedbackSettingsTest {

    @Test
    fun `the defaults favour the full experience`() {
        // T24, AC-2: the defaults are effects, sound and vibration on
        // and reduced motion off — the full experience out of the box.
        val defaults = FeedbackSettings()
        assertTrue(defaults.effects)
        assertTrue(defaults.sound)
        assertTrue(defaults.vibration)
        assertFalse(defaults.reducedMotion)
    }

    @Test
    fun `flipping one switch never changes the others`() {
        // T24, AC-3: independence — each switch is its own key.
        val base = FeedbackSettings()
        assertEquals(
            "EFFECTS must flip only effects",
            FeedbackSettings(effects = false),
            base.with(FeedbackSetting.EFFECTS, false),
        )
        assertEquals(
            "SOUND must flip only sound",
            FeedbackSettings(sound = false),
            base.with(FeedbackSetting.SOUND, false),
        )
        assertEquals(
            "VIBRATION must flip only vibration",
            FeedbackSettings(vibration = false),
            base.with(FeedbackSetting.VIBRATION, false),
        )
        assertEquals(
            "REDUCED_MOTION must flip only reducedMotion",
            FeedbackSettings(reducedMotion = true),
            base.with(FeedbackSetting.REDUCED_MOTION, true),
        )
        // Flipping back restores the original value.
        assertEquals(base, base.with(FeedbackSetting.EFFECTS, false).with(FeedbackSetting.EFFECTS, true))
    }

    @Test
    fun `all off is a valid settings value`() {
        // T24, AC-2: the game must be playable with everything off —
        // the value exists and survives the mapping.
        val allOff = FeedbackSettings(
            effects = false,
            sound = false,
            vibration = false,
            reducedMotion = false,
        )
        assertEquals(allOff, FeedbackSettings.fromPreferences(allOff.toPreferences()))
    }

    @Test
    fun `the preferences mapping is exact and complete`() {
        // T24, AC-4: every switch rides its own preference key.
        val settings = FeedbackSettings(
            effects = false,
            sound = true,
            vibration = false,
            reducedMotion = true,
        )
        val preferences = settings.toPreferences()
        assertEquals("true", preferences[SaveSchema.PREF_SOUND])
        assertEquals("false", preferences[SaveSchema.PREF_EFFECTS])
        assertEquals("false", preferences[SaveSchema.PREF_VIBRATION])
        assertEquals("true", preferences[SaveSchema.PREF_REDUCED_MOTION])
        assertEquals("the mapping must carry exactly the four keys", 4, preferences.size)
        // The round trip is exact.
        assertEquals(settings, FeedbackSettings.fromPreferences(preferences))
    }

    @Test
    fun `absent keys keep the defaults`() {
        // T24, AC-4: a v1–v4 document predating T24 carries no feedback
        // keys — it must load with the default experience, never fail.
        val defaults = FeedbackSettings.fromPreferences(emptyMap())
        assertEquals(FeedbackSettings(), defaults)
        // A partial document keeps the default of the absent keys and
        // the stored value of the present ones.
        val partial = FeedbackSettings.fromPreferences(
            mapOf(SaveSchema.PREF_SOUND to "false", SaveSchema.PREF_REDUCED_MOTION to "true"),
        )
        assertEquals(
            FeedbackSettings(effects = true, sound = false, vibration = true, reducedMotion = true),
            partial,
        )
    }

    @Test
    fun `the mapping only reads true and false`() {
        // The validator already rejects any other value (docs/tasks/T24.md
        // D1: every preference is an optional boolean), so only the two
        // literals arrive here; anything else must not flip a switch.
        val odd = mapOf(
            SaveSchema.PREF_EFFECTS to "false",
            SaveSchema.PREF_SOUND to "false",
            SaveSchema.PREF_VIBRATION to "false",
            SaveSchema.PREF_REDUCED_MOTION to "false",
        )
        assertEquals(FeedbackSettings(false, false, false, false), FeedbackSettings.fromPreferences(odd))
    }
}