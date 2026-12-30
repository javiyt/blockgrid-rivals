package dev.javiyt.blockgridrivals.app.save

import dev.javiyt.blockgridrivals.engine.newGame
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Document-model criteria of docs/tasks/T20.md (issue #20): the v4
 * shape that adds the stamp calendar to the save document.
 *
 * - AC-3: the stamps ride the same document as the victory — the codec
 *   writes them in the same serialization as the sessions and the
 *   unlocks, and the round trip is lossless (sorted, deduplicated
 *   epoch days).
 * - The chained migration of T20: a v3 document read by the current
 *   build becomes v4 with empty stamps and the revision preserved; a
 *   v2 or v3 document carrying the v4-only `stamps` key is malformed,
 *   not migratable (T18 AC-3 strict-unknown-key policy).
 * - The strict parser rejects a damaged `stamps` value (empty tokens,
 *   non-integer tokens, a trailing comma, a missing key) as invalid,
 *   never as data.
 * - The validator gates the semantics the parser does not: descending,
 *   duplicated, out-of-range and above-policy stamps are corruption.
 *
 * Reproducible data: fixed epoch days, no clock is read. No test is
 * disabled.
 */
class SaveDocumentV4Test {

    /** 2025-06-17: epochDay 20256, the reproducible stamp of the tests. */
    private val stamps = listOf(0L, 5L, 20256L)

    @Test
    fun `stamps round-trip through the codec`() {
        // AC-3: the stamps are part of the same document as the rest of
        // the save — one serialization carries sessions, unlocks and
        // stamps together, and the round trip is lossless.
        val document = SaveDocument.fromEngine(newGame(0L))
            .copy(stamps = stamps)
        val text = SaveSerializer.serialize(document)
        assertTrue(
            "the serialized document must carry the stamps in calendar order",
            text.contains("stamps=0,5,20256\n"),
        )

        val parsed = SaveSerializer.parse(text)
        assertTrue("expected Success but got $parsed", parsed is ParseResult.Success)
        assertEquals(document, (parsed as ParseResult.Success).document)

        // An empty calendar is the shared empty sentinel, never a line
        // with tokens.
        val empty = SaveDocument.fromEngine(newGame(0L))
        assertTrue(SaveSerializer.serialize(empty).contains("stamps=-\n"))
        val reparsed = SaveSerializer.parse(SaveSerializer.serialize(empty))
        assertTrue(reparsed is ParseResult.Success)
        assertEquals(emptyList<Long>(), (reparsed as ParseResult.Success).document.stamps)
    }

    @Test
    fun `a v3 document migrates with empty stamps preserving the revision`() {
        // The T20 migration: the chained v1 -> v2 -> v3 -> v4 path. A v3
        // document read by the current build becomes v4 with empty
        // stamps; the revision is preserved, never reset. The v3 text is
        // built from the current writer by downgrading the version and
        // dropping the v4-only stamp key (a v3 document carrying it is
        // malformed, never migrated).
        val v3 = SaveSerializer.serialize(
            SaveDocument.fromEngine(newGame(0L)).copy(revision = 7L, stamps = stamps),
        )
            .replace(
                "schema_version=${SaveSchema.SUPPORTED_SCHEMA_VERSION}\n",
                "schema_version=3\n",
            )
            .replace("stamps=0,5,20256\n", "")
        val parsed = SaveSerializer.parse(v3)
        assertTrue("expected Success but got $parsed", parsed is ParseResult.Success)
        val document = (parsed as ParseResult.Success).document
        assertEquals(SaveSchema.SUPPORTED_SCHEMA_VERSION, document.schemaVersion)
        assertTrue("a migrated v3 document starts with empty stamps", document.stamps.isEmpty())
        assertEquals(7L, document.revision)
        assertNotNull("the free slot survives the migration", document.freeSession)
    }

    @Test
    fun `a v3 document carrying a stamps key is malformed`() {
        // T18 AC-3 strict-unknown-key policy: `stamps` is not part of
        // v3, so a v3 document carrying it is malformed, not migratable.
        val v3 = SaveSerializer.serialize(
            SaveDocument.fromEngine(newGame(0L)).copy(stamps = stamps),
        )
            .replace(
                "schema_version=${SaveSchema.SUPPORTED_SCHEMA_VERSION}\n",
                "schema_version=3\n",
            )
        val parsed = SaveSerializer.parse(v3)
        assertTrue("expected Invalid but got $parsed", parsed is ParseResult.Invalid)
    }

    @Test
    fun `a v2 document carrying a stamps key is malformed`() {
        val v2 = SaveSerializer.serialize(
            SaveDocument.fromEngine(newGame(0L)).copy(stamps = stamps),
        )
            .replace(
                "schema_version=${SaveSchema.SUPPORTED_SCHEMA_VERSION}\n",
                "schema_version=2\n",
            )
        val parsed = SaveSerializer.parse(v2)
        assertTrue("expected Invalid but got $parsed", parsed is ParseResult.Invalid)
    }

    @Test
    fun `malformed stamps text is invalid`() {
        // The parser checks the shape only: every damaged value is
        // rejected, never guessed. The semantics (order, duplicates,
        // range) belong to the validator, the next test.
        val base = SaveSerializer.serialize(
            SaveDocument.fromEngine(newGame(0L)).copy(stamps = stamps),
        )
        val malformed = listOf(
            "stamps=1,,2\n",
            "stamps=1,2,\n",
            "stamps=abc\n",
            "stamps=\n",
            "stamps=1;2\n",
        )
        malformed.forEach { line ->
            val parsed = SaveSerializer.parse(base.replace("stamps=0,5,20256\n", line))
            assertTrue("expected Invalid for '$line' but got $parsed", parsed is ParseResult.Invalid)
        }

        // A v4 document without the required key is malformed.
        val missing = SaveSerializer.parse(base.replace("stamps=0,5,20256\n", ""))
        assertTrue("expected Invalid for a missing key but got $missing", missing is ParseResult.Invalid)
    }

    @Test
    fun `the validator gates damaged stamps as corruption`() {
        // The validator owns the semantics: descending, duplicated,
        // out-of-range and above-policy calendars are corruption, never
        // data; a valid ascending calendar is accepted.
        val valid = SaveDocument.fromEngine(newGame(0L)).copy(stamps = stamps)
        assertTrue(
            "a valid calendar must be accepted",
            SaveValidator.validate(valid) is SaveValidation.Success,
        )

        val descending = valid.copy(stamps = listOf(5L, 0L))
        assertCorrupted(descending)

        val duplicate = valid.copy(stamps = listOf(1L, 1L))
        assertCorrupted(duplicate)

        val aboveRange = valid.copy(stamps = listOf(Long.MAX_VALUE))
        assertCorrupted(aboveRange)

        val belowRange = valid.copy(stamps = listOf(Long.MIN_VALUE))
        assertCorrupted(belowRange)

        val abovePolicy = valid.copy(
            stamps = (0L..SaveSchema.MAX_STAMPS.toLong()).toList(),
        )
        assertCorrupted(abovePolicy)

        // The policy boundary itself is valid: exactly MAX_STAMPS
        // ascending stamps.
        val atPolicy = valid.copy(
            stamps = (0L until SaveSchema.MAX_STAMPS.toLong()).toList(),
        )
        assertTrue(
            "exactly MAX_STAMPS stamps must be accepted",
            SaveValidator.validate(atPolicy) is SaveValidation.Success,
        )
    }

    @Test
    fun `a future document is not overwritten and keeps its stamps`() {
        // AC-4 (schema forward-compatibility): a document of a newer
        // schema stays FutureVersion and the writer never touches it.
        val future = SaveSerializer.serialize(
            SaveDocument.fromEngine(newGame(0L)).copy(stamps = stamps),
        )
            .replace(
                "schema_version=${SaveSchema.SUPPORTED_SCHEMA_VERSION}\n",
                "schema_version=${SaveSchema.SUPPORTED_SCHEMA_VERSION + 1}\n",
            )
        val parsed = SaveSerializer.parse(future)
        // The parser still reads the shape of a future document (the
        // version gate lives in the validator, T18 D2).
        assertTrue("expected Success but got $parsed", parsed is ParseResult.Success)
        val document = (parsed as ParseResult.Success).document
        assertNotEquals(
            SaveSchema.SUPPORTED_SCHEMA_VERSION,
            document.schemaVersion,
        )
        assertEquals(SaveSchema.SUPPORTED_SCHEMA_VERSION + 1, document.schemaVersion)
        assertEquals(stamps, document.stamps)
    }

    private fun assertCorrupted(document: SaveDocument) {
        val result = SaveValidator.validate(document)
        assertTrue("expected Corrupted but got $result", result is SaveValidation.Corrupted)
    }
}