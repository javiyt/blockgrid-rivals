package dev.javiyt.blockgridrivals.engine.campaign

import dev.javiyt.blockgridrivals.engine.PieceId
import dev.javiyt.blockgridrivals.engine.ShapeCatalog
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * AC-1 of docs/tasks/T12.md (issue #12): the real included content is
 * read without programming each board by hand. The test resolves the
 * repository root from the working directory (Gradle runs `:engine`
 * tests with `engine/` as the working directory) and injects the file
 * text into [parseCampaign], keeping the reader pure.
 *
 * The pinned assertions: 24 levels L01–L24 in three chapters of eight,
 * the 12 shapes identical in code and order to the catalog of T03, and
 * the content unchanged by the load (out of scope clause of the sheet).
 */
class RealCampaignTest {

    @Test
    fun `real campaign file reads 24 levels in three chapters of eight`() {
        val result = parseCampaign(campaignText())

        assertTrue("expected Success but got $result", result is CampaignLoadResult.Success)
        val campaign = (result as CampaignLoadResult.Success).campaign

        assertEquals(1, campaign.version)
        assertEquals(24, campaign.levels.size)
        assertEquals((1..24).map { "L%02d".format(it) }, campaign.levels.map { it.id })

        // Three chapters of eight: Dawn L01–L08, Garden L09–L16, Observatory L17–L24.
        val expectedChapters = listOf(
            (1..8).map { "L%02d".format(it) },
            (9..16).map { "L%02d".format(it) },
            (17..24).map { "L%02d".format(it) },
        )
        expectedChapters.forEachIndexed { chapterIndex, expectedIds ->
            val chapter = chapterIndex + 1
            val inChapter = campaign.levels.filter { it.chapter == chapter }
            assertEquals(expectedIds, inChapter.map { it.id })
        }
    }

    @Test
    fun `real campaign shapes match ShapeCatalog codes in order`() {
        val campaign = (parseCampaign(campaignText()) as CampaignLoadResult.Success).campaign

        assertEquals(12, campaign.shapes.size)
        assertEquals(ShapeCatalog.shapes.map { it.code }, campaign.shapes)
    }

    @Test
    fun `loading does not change the content`() {
        val campaign = (parseCampaign(campaignText()) as CampaignLoadResult.Success).campaign

        // L01 as written in content/campaign.json: rows, batches and
        // thresholds preserved exactly (no normalization, no reordering).
        val l01 = campaign.levels.first { it.id == "L01" }
        assertEquals("XXXXXX..", l01.board.first())
        assertEquals(8, l01.board.size)
        assertEquals(
            listOf(
                listOf(PieceId.of(1), PieceId.of(7), PieceId.of(5)),
                listOf(PieceId.of(5), PieceId.of(5), PieceId.of(11)),
            ),
            l01.trays,
        )
        assertEquals(1, l01.goalLines)
        assertEquals(0, l01.goalGems)

        // L24 as written: the last level of the Observatory chapter.
        val l24 = campaign.levels.last()
        assertEquals("L24", l24.id)
        assertEquals(3, l24.chapter)
        assertEquals(7, l24.goalLines)
        assertEquals(6, l24.goalGems)
        assertEquals(7, l24.trays.size)
    }

    /**
     * Reads content/campaign.json by walking up from the working
     * directory until the repository root is found.
     */
    private fun campaignText(): String {
        var dir: File? = File(System.getProperty("user.dir"))
        while (dir != null) {
            val candidate = File(dir, "content/campaign.json")
            if (candidate.isFile) return candidate.readText()
            dir = dir.parentFile
        }
        throw AssertionError(
            "content/campaign.json not found from the working directory ${System.getProperty("user.dir")}",
        )
    }
}