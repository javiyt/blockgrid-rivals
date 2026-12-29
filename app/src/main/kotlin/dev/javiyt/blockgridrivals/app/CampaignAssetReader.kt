package dev.javiyt.blockgridrivals.app

import android.content.Context
import dev.javiyt.blockgridrivals.engine.campaign.CampaignLoadResult
import dev.javiyt.blockgridrivals.engine.campaign.parseCampaign

/**
 * Source of the campaign JSON text (docs/tasks/T12.md, point 1): the
 * reader in `:engine` is pure, so the app layer injects the text. The
 * production source reads the packaged asset; the tests inject fixtures.
 */
interface CampaignTextSource {

    /** The full text of campaign.json. */
    fun text(): String
}

/**
 * Reads `campaign.json` from the app assets. It is the only file copied
 * from `content/` into the APK (docs/RULES.md «Included campaign»: «Only
 * the campaign JSON is packaged as a game resource»; the solutions are
 * test data and must not ship, AC-3 of docs/tasks/T12.md).
 */
class AssetCampaignTextSource(private val context: Context) : CampaignTextSource {

    override fun text(): String =
        context.assets.open(CAMPAIGN_ASSET).use { it.readBytes().toString(Charsets.UTF_8) }

    private companion object {
        const val CAMPAIGN_ASSET = "campaign.json"
    }
}

/**
 * Parses the campaign from [source]. Invalid content returns
 * [CampaignLoadResult.Failure] with the level ID and the field of each
 * error and never throws (docs/tasks/T12.md, point 3: «An error must
 * leave Free available» — Free mode does not consult the catalog).
 */
fun loadCampaign(source: CampaignTextSource): CampaignLoadResult =
    parseCampaign(source.text())