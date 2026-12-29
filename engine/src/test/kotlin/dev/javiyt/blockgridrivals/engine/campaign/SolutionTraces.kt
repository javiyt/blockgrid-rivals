package dev.javiyt.blockgridrivals.engine.campaign

import java.io.File

/**
 * Test data reader for content/solutions.json (docs/tasks/T14.md).
 *
 * The `:engine` module is pure and has no JSON dependency, and the
 * production parser [parseCampaign] keeps its scanner private, so this
 * file provides a minimal, strict scanner for the solutions document
 * (an object mapping level IDs to traces of `[slot, row, column]`
 * triples). It lives in the test source set only: solutions.json never
 * reaches production (`syncCampaignAsset` copies campaign.json alone,
 * docs/tasks/T12.md out of scope clause).
 *
 * The scanner reports errors localized to the level ID and the field,
 * mirroring the [CampaignError] style of the loader, so a reformatted or
 * malformed document fails with an exact message instead of a wrong
 * replay.
 */

/** One action of a solution trace: a tray slot and the anchor of the piece. */
data class ReplayStep(val slot: Int, val row: Int, val column: Int)

/**
 * Reads content/solutions.json from the repository root and parses it.
 * The lookup walks up from the working directory until the root is
 * found (Gradle runs `:engine` tests with `engine/` as the working
 * directory; same pattern as RealCampaignTest).
 */
fun readSolutions(): Map<String, List<ReplayStep>> = parseSolutions(contentFileText("content/solutions.json"))

/**
 * Parses the solutions document [text]: an object whose keys are level
 * IDs and whose values are non-empty traces of `[slot, row, column]`
 * triples. Insertion order follows the file.
 *
 * @throws IllegalArgumentException with a message localized to the level
 *   ID and the field when the document is malformed or a trace does not
 *   hold exactly three numbers per action.
 */
fun parseSolutions(text: String): Map<String, List<ReplayStep>> {
    var i = 0
    fun fail(detail: String): Nothing =
        throw IllegalArgumentException("solutions.json: $detail (at offset $i)")

    fun skipWs() {
        while (i < text.length && text[i].isWhitespace()) i++
    }
    fun expect(char: Char, what: String) {
        if (i >= text.length || text[i] != char) {
            val found = if (i < text.length) "'${text[i]}'" else "end of document"
            fail("expected $what ('$char') but found $found")
        }
        i++
    }

    skipWs()
    expect('{', "the opening brace of the document")
    val result = LinkedHashMap<String, List<ReplayStep>>()
    skipWs()
    if (i < text.length && text[i] == '}') return result

    while (true) {
        skipWs()
        if (i >= text.length || text[i] != '"') fail("expected a level ID key")
        val keyStart = i + 1
        var j = keyStart
        while (j < text.length && text[j] != '"') j++
        if (j >= text.length) fail("unterminated key string")
        val key = text.substring(keyStart, j)
        i = j + 1
        skipWs()
        expect(':', "the colon after the key \"$key\"")
        skipWs()
        expect('[', "the trace array of \"$key\"")

        val trace = mutableListOf<ReplayStep>()
        skipWs()
        if (i < text.length && text[i] == ']') {
            i++
        } else {
            while (true) {
                skipWs()
                expect('[', "an action array of the trace of \"$key\"")
                val numbers = mutableListOf<Int>()
                while (true) {
                    skipWs()
                    val start = i
                    if (i < text.length && text[i] == '-') i++
                    while (i < text.length && text[i].isDigit()) i++
                    if (i == start || (i == start + 1 && text[start] == '-')) {
                        fail("expected a number in an action of \"$key\"")
                    }
                    numbers += text.substring(start, i).toIntOrNull() ?: fail("invalid number in an action of \"$key\"")
                    skipWs()
                    if (i < text.length && text[i] == ',') {
                        i++
                        continue
                    }
                    break
                }
                expect(']', "the closing bracket of an action of \"$key\"")
                if (numbers.size != 3) {
                    fail("the action $numbers of \"$key\" has ${numbers.size} numbers, expected 3 (slot, row, column)")
                }
                trace += ReplayStep(numbers[0], numbers[1], numbers[2])
                skipWs()
                if (i < text.length && text[i] == ',') {
                    i++
                    continue
                }
                break
            }
            expect(']', "the closing bracket of the trace of \"$key\"")
        }
        if (result.put(key, trace) != null) fail("duplicate key \"$key\"")
        skipWs()
        if (i < text.length && text[i] == ',') {
            i++
            continue
        }
        break
    }
    skipWs()
    expect('}', "the closing brace of the document")
    skipWs()
    if (i != text.length) fail("trailing content after the document")
    return result
}

/**
 * Reads [relativePath] under the repository root by walking up from the
 * working directory until the file is found. Local copy of the pattern
 * used by the existing campaign tests (their helpers are private);
 * duplicated instead of modifying already merged code (AGENTS.md:
 * «Respect others' changes»).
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