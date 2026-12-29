package dev.javiyt.blockgridrivals.app

import dev.javiyt.blockgridrivals.engine.campaign.CampaignLoadResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Seam test of the campaign reading adapter (docs/tasks/T12.md, point 1:
 * «Inject text into the reader in tests»). The fake source replaces the
 * packaged asset, so the test runs without Android; the real asset is
 * read by [AssetCampaignTextSource] and exercised when a session starts
 * (T13). Invalid content must return [CampaignLoadResult.Failure] without
 * throwing, so Free mode stays available (point 3 of the sheet).
 */
class CampaignAssetReaderTest {

    /** Fake text source with the injected campaign text (norm of AGENTS.md). */
    private class FakeSource(private val text: String) : CampaignTextSource {
        override fun text(): String = text
    }

    @Test
    fun `valid campaign text from the source loads as Success`() {
        val result = loadCampaign(FakeSource(VALID_CAMPAIGN))

        val campaign = (result as CampaignLoadResult.Success).campaign
        assertEquals(1, campaign.version)
        assertEquals(listOf("X"), campaign.shapes)
        assertEquals(listOf("L01"), campaign.levels.map { it.id })
        assertEquals(1, campaign.levels.single().chapter)
    }

    @Test
    fun `invalid campaign text from the source loads as Failure without throwing`() {
        val result = loadCampaign(FakeSource("{ broken"))

        assertTrue("expected Failure but got $result", result is CampaignLoadResult.Failure)
        assertEquals("json", (result as CampaignLoadResult.Failure).errors.single().field)
    }

    private companion object {

        /** Minimal valid campaign: one level, one shape, empty board. */
        val VALID_CAMPAIGN = """
            {
              "version": 1,
              "shapes": ["X"],
              "levels": [
                {
                  "id": "L01",
                  "chapter": 1,
                  "board": [
                    "........",
                    "........",
                    "........",
                    "........",
                    "........",
                    "........",
                    "........",
                    "........"
                  ],
                  "trays": [[0, 0, 0]],
                  "goalLines": 1,
                  "goalGems": 0
                }
              ]
            }
        """.trimIndent()
    }
}