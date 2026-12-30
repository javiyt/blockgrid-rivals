package dev.javiyt.blockgridrivals.engine.balance

import dev.javiyt.blockgridrivals.engine.campaign.CampaignLevel
import dev.javiyt.blockgridrivals.engine.campaign.CampaignLoadResult
import dev.javiyt.blockgridrivals.engine.campaign.parseCampaign
import java.io.File

/**
 * Entry point of the opt-in T26 sweep (docs/tasks/T26.md): 500 Free
 * seeds (`0..499`, turn limit 300) for each of the two strategies, plus
 * every Adventure level of `content/campaign.json` with both strategies.
 *
 * The extensive simulation never runs on push or PR (the issue's
 * out-of-scope clause): this `main` lives in the test source set, is
 * invoked only by the Gradle task `balanceSimulation` and by
 * `scripts/balance.sh`. The output is a deterministic data body between
 * the [BEGIN_MARKER] and [END_MARKER] markers: integers and fixed-order
 * tables only, no clock, no floating point and no unstable ordering, so
 * two runs produce byte-identical bodies (acceptance criterion 2 of the
 * issue; the script diffs them). The non-deterministic header (date,
 * revision, duration) belongs to the script, never to this program.
 */

/** Number of Free seeds of the sweep (issue point 1: seeds 0 to 499). */
const val SWEEP_SEED_COUNT: Int = 500

/** Turn limit of the sweep (issue point 1: limit of 300 turns). */
const val SWEEP_TURN_LIMIT: Int = 300

/** Start marker of the deterministic data body. */
const val BEGIN_MARKER: String = "BEGIN_BALANCE_DATA"

/** End marker of the deterministic data body. */
const val END_MARKER: String = "END_BALANCE_DATA"

fun main() {
    println(BEGIN_MARKER)
    println("# T26 balance sweep - deterministic data body (docs/tasks/T26.md)")
    println("# Free: seeds 0..${SWEEP_SEED_COUNT - 1}, turn limit $SWEEP_TURN_LIMIT.")
    println("# Adventure: content/campaign.json, both strategies, finite batches.")

    printFreeSection()
    printCampaignSection()

    println(END_MARKER)
}

/**
 * Free mode section: per strategy, the aggregates of sheet point 2
 * (median, p10 and p90 of turns and points, endings before turn 10,
 * combos, maximum streak and truncated sessions) and one deterministic
 * row per seed.
 */
private fun printFreeSection() {
    for (strategy in BalanceStrategy.entries) {
        val results = (0L until SWEEP_SEED_COUNT.toLong()).map { seed ->
            simulateFree(seed, strategy, SWEEP_TURN_LIMIT)
        }
        val turns = sortedValues(results.map { it.turns })
        val points = sortedValues(results.map { it.points })
        val terminal = results.count { it.terminal }
        val truncated = results.count { it.truncated }
        check(terminal + truncated == SWEEP_SEED_COUNT) {
            "strategy $strategy: terminal ($terminal) + truncated ($truncated) != $SWEEP_SEED_COUNT"
        }
        println()
        println("SECTION FREE")
        println("STRATEGY ${strategy.name}")
        println("GAMES $SWEEP_SEED_COUNT")
        println("TERMINAL $terminal")
        println("TRUNCATED $truncated")
        println("TURNS_MEDIAN ${percentile(turns, 50)}")
        println("TURNS_P10 ${percentile(turns, 10)}")
        println("TURNS_P90 ${percentile(turns, 90)}")
        println("POINTS_MEDIAN ${percentile(points, 50)}")
        println("POINTS_P10 ${percentile(points, 10)}")
        println("POINTS_P90 ${percentile(points, 90)}")
        println("ENDINGS_BEFORE_TURN_10 ${results.count { it.terminal && it.turns < 10 }}")
        println("COMBOS ${results.count { it.clearingMoves > 0 }}")
        println("TOTAL_LINES ${results.sumOf { it.totalLines }}")
        println("MAX_STREAK ${results.maxOf { it.maxStreak }}")
        println("SEED_DATA")
        for (result in results) {
            val classification = if (result.terminal) "TERMINAL" else "TRUNCATED"
            println(
                "${result.seed} ${result.turns} ${result.points} $classification " +
                    "${result.maxStreak} ${result.clearingMoves} ${result.totalLines} ${result.endReason.name}",
            )
        }
    }
}

/**
 * Adventure section: one deterministic row per level and strategy
 * (level order L01..L24, then strategy order): the deterministic proxy
 * of «attempts per level» — outcome, turns, points, batches played,
 * lines and gems. The human attempts and the difficulty-jump marking
 * need the test with people and stay pending (issue point 2).
 */
private fun printCampaignSection() {
    val (contentVersion, levels) = loadCampaign()
    println()
    println("SECTION CAMPAIGN")
    println("CONTENT_VERSION $contentVersion")
    println("LEVEL_DATA")
    for (level in levels) {
        for (strategy in BalanceStrategy.entries) {
            val result = simulateCampaign(level, contentVersion, strategy, SWEEP_TURN_LIMIT)
            println(
                "${result.levelId} ${result.strategy.name} ${result.outcome} ${result.turns} " +
                    "${result.points} ${result.batchesPlayed} ${result.lines} ${result.gems}",
            )
        }
    }
}

/**
 * Reads `content/campaign.json` from the repository (walking up from the
 * working directory, the precedent of RealCampaignTest) and returns its
 * version and levels. The sweep fails loudly on invalid content: the
 * report would otherwise present data of a broken campaign.
 */
internal fun loadCampaign(): Pair<Int, List<CampaignLevel>> {
    var dir: File? = File(System.getProperty("user.dir"))
    while (dir != null) {
        val candidate = File(dir, "content/campaign.json")
        if (candidate.isFile) {
            val result = parseCampaign(candidate.readText())
            val campaign = (result as? CampaignLoadResult.Success)?.campaign
                ?: error("content/campaign.json is invalid: $result")
            return campaign.version to campaign.levels
        }
        dir = dir.parentFile
    }
    error("content/campaign.json not found from the working directory ${System.getProperty("user.dir")}")
}