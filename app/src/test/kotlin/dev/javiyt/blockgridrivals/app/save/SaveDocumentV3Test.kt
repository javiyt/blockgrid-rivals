package dev.javiyt.blockgridrivals.app.save

import dev.javiyt.blockgridrivals.engine.GameMode
import dev.javiyt.blockgridrivals.engine.GamePhase
import dev.javiyt.blockgridrivals.engine.ShapeCatalog
import dev.javiyt.blockgridrivals.engine.campaign.Campaign
import dev.javiyt.blockgridrivals.engine.campaign.CampaignLevel
import dev.javiyt.blockgridrivals.engine.dailyLevelIndex
import dev.javiyt.blockgridrivals.engine.dailySessionId
import dev.javiyt.blockgridrivals.engine.PieceId
import dev.javiyt.blockgridrivals.engine.newDailyGame
import dev.javiyt.blockgridrivals.engine.newGame
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Document-model criteria of docs/tasks/T19.md (issue #19), the v3 shape
 * that backs the daily session slot and its start date:
 *
 * - `SaveDocument.fromEngine` fills only the `daily.` slot for a daily
 *   state; the slot carries the ISO-8601 challenge date and the mirror
 *   indicator, and the two previous slots stay empty (one session per
 *   mode, T18 AC-4 extended to three modes).
 * - The daily slot round-trips deterministically through the codec:
 *   `daily.challenge_date` and `daily.mirrored` are data, never derived
 *   from the clock (the engine stays pure; docs/RULES.md: «If the day
 *   changes during a game the start date is respected»).
 * - The chained migration of docs/tasks/T19.md D3 (extended by T20):
 *   a v2 document read by the current build becomes a document of the
 *   supported schema with an empty daily slot and empty stamps and the
 *   revision preserved; a v2 document carrying daily keys is malformed,
 *   not migratable.
 * - The strict parser still rejects unknown keys and incomplete slots;
 *   the validator rejects a damaged daily slot (unparsable date, missing
 *   mirror indicator) as corruption, never as data.
 *
 * Reproducible data: a hand-crafted single-level catalog and fixed
 * dates; no clock is read. No test is disabled.
 */
class SaveDocumentV3Test {

    /**
     * 2025-06-17: epochDay 20256, a multiple of 24, so the level of the
     * day is the first of the catalog (index 0) and the single-level
     * fixture serves it (docs/RULES.md: floorMod(epochDay, 24)).
     */
    private val date = LocalDate.of(2025, 6, 17)

    @Test
    fun `fromEngine fills only the daily slot with the date and the mirror indicator`() {
        // A daily state fills the `daily.` slot and leaves the free and
        // campaign slots empty; the slot carries the start date as ISO
        // text and the mirror indicator (T19).
        val state = newDailyGame(referenceCampaign(), campaignVersion(), date)
        val document = SaveDocument.fromEngine(state)
        assertEquals(SaveSchema.SUPPORTED_SCHEMA_VERSION, document.schemaVersion)
        assertEquals(0L, document.revision)
        assertNull("a daily document must not fill the free slot", document.freeSession)
        assertNull("a daily document must not fill the campaign slot", document.campaignSession)
        val slot = requireNotNull(document.dailySession)
        assertEquals(GameMode.DAILY, slot.mode)
        assertEquals(GamePhase.PLAYING, slot.phase)
        assertEquals(date.toString(), slot.challengeDate.toString())
        assertTrue("the daily slot must carry the mirror indicator", slot.mirrored)

        // The Free direction: the daily slot stays empty (one session per
        // mode).
        val free = SaveDocument.fromEngine(newGame(0L))
        assertNull("a Free document must not fill the daily slot", free.dailySession)
    }

    @Test
    fun `the daily slot round-trips deterministically with its date and mirror`() {
        val state = newDailyGame(referenceCampaign(), campaignVersion(), date)
        val document = SaveDocument.fromEngine(state)

        val text = SaveSerializer.serialize(document)
        assertTrue(
            "the daily slot must serialize its challenge date",
            text.contains("daily.challenge_date=${date}"),
        )
        assertTrue(
            "the daily slot must serialize its mirror indicator",
            text.contains("daily.mirrored=1"),
        )

        val again = SaveSerializer.parse(text)
        assertTrue("expected Success but got $again", again is ParseResult.Success)
        val restored = (again as ParseResult.Success).document
        assertEquals(document, restored)
        assertEquals(date.toString(), requireNotNull(restored.dailySession).challengeDate)
        assertTrue(requireNotNull(restored.dailySession).mirrored)

        // Serializing twice is byte-identical: the codec is deterministic
        // and the date is data, not a clock reading.
        assertEquals(text, SaveSerializer.serialize(restored))
    }

    @Test
    fun `a v2 document migrates with an empty daily slot preserving the revision`() {
        // D3 of T19, extended by T20: the migration is chained (v1 -> v2
        // -> v3 -> v4). A v2 document read by the current build becomes
        // v4 with an empty daily slot and empty stamps; the revision is
        // preserved, never reset. The v2 text is built from the current
        // writer by downgrading the version and dropping the v4-only
        // stamp key (a v2 document carrying it is malformed, never
        // migrated).
        val v2 = SaveSerializer.serialize(SaveDocument.fromEngine(newGame(0L)))
            .replace("schema_version=${SaveSchema.SUPPORTED_SCHEMA_VERSION}\n", "schema_version=2\n")
            .replace("stamps=-\n", "")
        val parsed = SaveSerializer.parse(v2)
        assertTrue("expected Success but got $parsed", parsed is ParseResult.Success)
        val document = (parsed as ParseResult.Success).document
        assertEquals(SaveSchema.SUPPORTED_SCHEMA_VERSION, document.schemaVersion)
        assertNull("a migrated v2 document starts with an empty daily slot", document.dailySession)
        assertTrue("a migrated v2 document starts with empty stamps", document.stamps.isEmpty())
        assertNotNull("the free slot survives the migration", document.freeSession)
        assertEquals(0L, document.revision)
    }

    @Test
    fun `a v2 document carrying daily keys is malformed not migratable`() {
        // The daily slot is part of schema v3 only: a v2 document with
        // daily keys is rejected by the parser, not migrated (the
        // unknown-slot policy of T18 AC-3). The v4-only stamp key is
        // dropped first so the rejection comes from the daily keys.
        val state = newDailyGame(referenceCampaign(), campaignVersion(), date)
        val v3 = SaveDocument.fromEngine(state).copy(freeSession = null, campaignSession = null)
        val v2 = SaveSerializer.serialize(v3)
            .replace("schema_version=${SaveSchema.SUPPORTED_SCHEMA_VERSION}\n", "schema_version=2\n")
            .replace("stamps=-\n", "")
        val result = SaveSerializer.parse(v2)
        assertTrue(
            "a v2 document with daily keys must be Invalid but got $result",
            result is ParseResult.Invalid,
        )
    }

    @Test
    fun `an incomplete or unknown daily key is invalid`() {
        val valid = SaveSerializer.serialize(
            SaveDocument.fromEngine(
                newDailyGame(referenceCampaign(), campaignVersion(), date),
            ),
        )
        val dateLine = "daily.challenge_date=${date}"
        val mirrorLine = "daily.mirrored=1"
        val cases = mapOf(
            "missing challenge date" to valid.replace("$dateLine\n", ""),
            "missing mirror indicator" to valid.replace("$mirrorLine\n", ""),
            "unknown daily key" to "$valid\ndaily.bogus=1\n",
            "empty challenge date" to valid.replace(dateLine, "daily.challenge_date="),
            "non-boolean mirror" to valid.replace(mirrorLine, "daily.mirrored=maybe"),
        )
        for ((name, text) in cases) {
            val result = SaveSerializer.parse(text)
            assertTrue(
                "$name must be Invalid but got $result",
                result is ParseResult.Invalid,
            )
        }
    }

    @Test
    fun `the validator gates a damaged daily slot as corruption`() {
        val state = newDailyGame(referenceCampaign(), campaignVersion(), date)
        val valid = SaveDocument.fromEngine(state)
        assertTrue(
            "a daily document with its date must be valid",
            SaveValidator.validate(valid) is SaveValidation.Success,
        )

        val cases = mapOf(
            "unparsable challenge date" to valid.copy(
                dailySession = requireNotNull(valid.dailySession).copy(
                    challengeDate = "not-a-date",
                ),
            ),
            "missing challenge date" to valid.copy(
                dailySession = requireNotNull(valid.dailySession).copy(challengeDate = null),
            ),
            "missing mirror indicator" to valid.copy(
                dailySession = requireNotNull(valid.dailySession).copy(mirrored = false),
            ),
        )
        for ((name, document) in cases) {
            val result = SaveValidator.validate(document)
            assertTrue(
                "$name must be Corrupted but got $result",
                result is SaveValidation.Corrupted,
            )
        }

        // A daily session inside another slot is corruption: the slot
        // key and the mode must agree (T18 AC-3 extended to three modes).
        val misplaced = valid.copy(
            freeSession = requireNotNull(valid.dailySession),
            dailySession = null,
        )
        assertTrue(
            "a daily session in the free slot must be Corrupted",
            SaveValidator.validate(misplaced) is SaveValidation.Corrupted,
        )
        val freeWithDate = SaveDocument.fromEngine(newGame(0L)).copy(
            freeSession = requireNotNull(SaveDocument.fromEngine(newGame(0L)).freeSession)
                .copy(challengeDate = date.toString(), mirrored = true),
        )
        assertTrue(
            "a free session carrying a challenge date must be Corrupted",
            SaveValidator.validate(freeWithDate) is SaveValidation.Corrupted,
        )
    }

    /**
     * A single-level catalog of the same shape as the real campaign: the
     * save tests must not depend on the content files, and the level of
     * the day is deterministic for a fixed date (T19).
     */
    private fun referenceCampaign(): Campaign = Campaign(
        version = campaignVersion(),
        shapes = ShapeCatalog.shapes.map { it.code },
        levels = listOf(
            CampaignLevel(
                id = "L01",
                chapter = 1,
                board = listOf(
                    "XXXXXX..",
                    "........",
                    "........",
                    "........",
                    "........",
                    "........",
                    "........",
                    "........",
                ),
                trays = listOf(listOf(PieceId(0), PieceId(1), PieceId(2))),
                goalLines = 1,
                goalGems = 0,
            ),
        ),
    )

    private fun campaignVersion(): Int = 1

    @Test
    fun `the daily session identity is stable for the same date and catalog`() {
        // The save must reproduce the same session for the same date and
        // catalog (the seed is derived from the date, T19): the identity
        // the daily slot stores is exactly the engine one.
        val state = newDailyGame(referenceCampaign(), campaignVersion(), date)
        val index = dailyLevelIndex(date.toEpochDay())
        val expectedSeed = dailySessionId(
            campaignVersion(),
            referenceCampaign().levels[index].id,
            date.toEpochDay(),
        )
        assertEquals(expectedSeed, state.deal.seed)
    }

    @Test
    fun `the daily index of the fixed date is the cycle position`() {
        // Reproducible data: the fixed date maps to its cycle position
        // by floorMod(epochDay, 24) (docs/RULES.md).
        val expected = Math.floorMod(date.toEpochDay(), 24L).toInt()
        assertEquals(expected, dailyLevelIndex(date.toEpochDay()))
    }
}