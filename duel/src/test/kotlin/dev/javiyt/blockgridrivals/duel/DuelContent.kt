package dev.javiyt.blockgridrivals.duel

import dev.javiyt.blockgridrivals.engine.campaign.Campaign
import dev.javiyt.blockgridrivals.engine.campaign.CampaignLoadResult
import dev.javiyt.blockgridrivals.engine.campaign.CampaignLevel
import dev.javiyt.blockgridrivals.engine.campaign.parseCampaign
import dev.javiyt.blockgridrivals.engine.PieceId
import java.io.File

/**
 * Test data reader for content/campaign.json in the `:duel` suite
 * (docs/tasks/T29.md). The production code of `:duel` is pure (no I/O):
 * the content reaches it as values, and only the tests read the real
 * file.
 *
 * The lookup walks up from the working directory until the repository
 * root is found (Gradle runs `:duel` tests with `duel/` as the working
 * directory). This duplicates the pattern of the engine campaign tests
 * (SolutionTraces.contentFileText) instead of modifying already merged
 * code (AGENTS.md: «Respect others' changes»).
 */

/**
 * Reads [relativePath] under the repository root by walking up from the
 * working directory until the file is found.
 */
fun contentFileText(relativePath: String): String {
    var dir: File? = File(System.getProperty("user.dir"))
    while (dir != null) {
        val candidate = File(dir, relativePath)
        if (candidate.isFile) return candidate.readText()
        dir = dir.parentFile
    }
    throw AssertionError("$relativePath not found from ${System.getProperty("user.dir")}")
}

/** Parses the real content/campaign.json; fails the test when invalid. */
fun realCampaign(): Campaign {
    val result = parseCampaign(contentFileText("content/campaign.json"))
    check(result is CampaignLoadResult.Success) { "expected Success but got $result" }
    return result.campaign
}

/** The level [id] of the real campaign (L01–L24). */
fun realLevel(campaign: Campaign, id: String): CampaignLevel =
    campaign.levels.firstOrNull { it.id == id }
        ?: error("level $id not found in the real campaign")

/**
 * Hand-built level for the fixture vectors (deterministic data, norm
 * of AGENTS.md): id [id], the eight [board] rows, the finite [trays]
 * (each a triple of shape indices) and the cumulative goals.
 */
fun handBuiltLevel(
    id: String,
    board: List<String>,
    trays: List<List<Int>>,
    goalLines: Int,
    goalGems: Int,
): CampaignLevel = CampaignLevel(
    id = id,
    chapter = 1,
    board = board,
    trays = trays.map { batch -> batch.map { PieceId.of(it) } },
    goalLines = goalLines,
    goalGems = goalGems,
)