package dev.javiyt.blockgridrivals.app

import dev.javiyt.blockgridrivals.R
import dev.javiyt.blockgridrivals.engine.Anchor
import dev.javiyt.blockgridrivals.engine.PieceId
import dev.javiyt.blockgridrivals.engine.campaign.CampaignLevel

/**
 * The three exercises of the tutorial (docs/tasks/T22.md): hand-built
 * [CampaignLevel] fixtures played with the production engine — the
 * tutorial «reuses the production engine and localized texts» (sheet
 * point 3) — with no catalog coupling and no content changes.
 *
 * Determinism by construction (docs/tasks/T22.md, AC-1/AC-2): each
 * exercise is a single-batch session whose tray holds three copies of
 * the taught piece, and the only placement that completes a line is the
 * one the exercise teaches:
 *
 * - Exercise 1 plays the L01 position of docs/RULES.md («L01 has six
 *   blocks in the top row») with the horizontal pair in every slot: the
 *   only anchor that closes row 0 is G1, (0, 6), which adds exactly 14
 *   points from streak zero (`n=2, L=1`: `2 + 12·1² + 0`).
 * - Exercise 2 is the cross of docs/RULES.md («Prepare row 1 and column
 *   5 full except (1,5)»): only the free intersection (1, 5) completes
 *   a line, and the dot there clears 15 cells and adds exactly 49 from
 *   streak zero (`n=1, L=2`: `1 + 12·4 + 0`), completing two lines at
 *   once.
 * - Exercise 3 marks a gem in a row with two final slots and gives the
 *   horizontal pair (docs/tasks/T22.md, point 2): only the pair on the
 *   last two cells closes the row, and the gem is collected when its
 *   cell is cleared (docs/RULES.md).
 *
 * The fixtures are validated by [newCampaignGame] (eight rows of eight
 * characters, symbols `.`, `X` and `*`, at least one batch, every batch
 * a triple), so a malformed fixture fails fast instead of playing a
 * wrong session. The level IDs are tutorial-local (`TUT1`–`TUT3`) and
 * the sessions are never recorded: the tutorial is isolated from the
 * campaign progress, the Free record and the stamps (docs/tasks/T22.md,
 * AC-3).
 */

/**
 * One exercise of the tutorial: the hand-built level it plays, the
 * prompt it shows and the metadata of the taught move, so the tests can
 * pin the expected outcome without replaying the whole UI.
 */
data class TutorialExercise(
    /** Zero-based order of the exercise inside the tutorial. */
    val index: Int,

    /** Hand-built level the session is created from. */
    val level: CampaignLevel,

    /** Prompt string resource shown while the exercise plays. */
    val promptRes: Int,

    /** Tray slot of the taught move (0 = A, 1 = B, 2 = C). */
    val winningSlot: Int,

    /** Anchor of the taught move: top-left corner of the piece box. */
    val winningAnchor: Anchor,

    /** Points the taught move adds from streak zero (docs/RULES.md). */
    val expectedPoints: Long,
)

/** The three exercises of the tutorial, in order (docs/tasks/T22.md). */
object TutorialExercises {

    /**
     * Content version carried by the tutorial fixtures: the same as the
     * included campaign document, so the session identity derived from
     * it ([campaignSessionId]) is well-formed. The fixtures never ride
     * the catalog and are never persisted.
     */
    const val CONTENT_VERSION: Int = 1

    /** The piece IDs taught by the exercises, from the catalog order. */
    private val DOT: PieceId = PieceId.of(0)
    private val PAIR_H: PieceId = PieceId.of(1)

    /** The exercises in tutorial order: pair at G1, cross dot, gem row. */
    fun all(): List<TutorialExercise> = listOf(exercise1(), exercise2(), exercise3())

    /**
     * Exercise 1 (docs/tasks/T22.md, point 1): the L01 position — six
     * blocks in the top row — with the horizontal pair in every slot.
     * The only winning placement is the pair at G1, (0, 6): it closes
     * row 0 and adds exactly 14 points (docs/RULES.md reference cases).
     */
    fun exercise1(): TutorialExercise = TutorialExercise(
        index = 0,
        level = CampaignLevel(
            id = "TUT1",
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
            trays = listOf(listOf(PAIR_H, PAIR_H, PAIR_H)),
            goalLines = 1,
            goalGems = 0,
        ),
        promptRes = R.string.tutorial_prompt_1,
        winningSlot = 0,
        winningAnchor = Anchor(row = 0, column = 6),
        expectedPoints = 14L,
    )

    /**
     * Exercise 2 (docs/tasks/T22.md, point 2): the cross of
     * docs/RULES.md — row 1 and column 5 complete except the free
     * intersection (1, 5) — with the dot in every slot. The dot at the
     * intersection clears 15 cells, completes two lines at once and
     * adds exactly 49 points from streak zero.
     */
    fun exercise2(): TutorialExercise = TutorialExercise(
        index = 1,
        level = CampaignLevel(
            id = "TUT2",
            chapter = 1,
            board = listOf(
                ".....X..",
                "XXXXX.XX",
                ".....X..",
                ".....X..",
                ".....X..",
                ".....X..",
                ".....X..",
                ".....X..",
            ),
            trays = listOf(listOf(DOT, DOT, DOT)),
            goalLines = 2,
            goalGems = 0,
        ),
        promptRes = R.string.tutorial_prompt_2,
        winningSlot = 0,
        winningAnchor = Anchor(row = 1, column = 5),
        expectedPoints = 49L,
    )

    /**
     * Exercise 3 (docs/tasks/T22.md, point 2): a row with a gem and two
     * final free slots, with the horizontal pair in every slot. Only the
     * pair on the last two cells closes the row, and the gem is
     * collected when its cell is cleared (docs/RULES.md).
     */
    fun exercise3(): TutorialExercise = TutorialExercise(
        index = 2,
        level = CampaignLevel(
            id = "TUT3",
            chapter = 1,
            board = listOf(
                "XXXXX*..",
                "........",
                "........",
                "........",
                "........",
                "........",
                "........",
                "........",
            ),
            trays = listOf(listOf(PAIR_H, PAIR_H, PAIR_H)),
            goalLines = 1,
            goalGems = 1,
        ),
        promptRes = R.string.tutorial_prompt_3,
        winningSlot = 0,
        winningAnchor = Anchor(row = 0, column = 6),
        expectedPoints = 14L,
    )
}