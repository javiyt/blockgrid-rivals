package dev.javiyt.blockgridrivals.app

import dev.javiyt.blockgridrivals.engine.Offset
import dev.javiyt.blockgridrivals.engine.Shape

/**
 * Text description of a piece for screen readers and for the tests
 * (docs/tasks/T23.md, AC-4): the occupancy pattern of the shape, in
 * the notation of the catalog codes (docs/RULES.md «Catalog v1») —
 * rows of `X` (occupied) and `.` (empty) joined by `/`. The pattern
 * is derived from the offsets of the shape, the same normalized source
 * [dev.javiyt.blockgridrivals.engine.ShapeDecoder] decodes the codes
 * from: no new engine code and no duplicated geometry.
 *
 * Pure JVM object: testable without Compose and without a device
 * ([PieceDescriptionTest] locks the pattern of the twelve shapes of
 * the catalog against their codes). The full description assembled by
 * the tray — name, dimensions and pattern — lives in the string
 * resource `piece_description` of strings.xml.
 */
object PieceDescription {

    /**
     * Occupancy pattern of [shape]: the rows of its bounding box, `X`
     * for an occupied cell and `.` for an empty one, joined by `/`.
     * The result is identical to [Shape.code] for the shapes of the
     * catalog (the decoder normalizes the code to the top-left anchor,
     * the same normalization the offsets carry).
     */
    fun patternOf(shape: Shape): String {
        val rows = ArrayList<String>(shape.height)
        for (row in 0 until shape.height) {
            val line = StringBuilder(shape.width)
            for (column in 0 until shape.width) {
                line.append(if (shape.contains(Offset(row, column))) 'X' else '.')
            }
            rows += line.toString()
        }
        return rows.joinToString("/")
    }
}