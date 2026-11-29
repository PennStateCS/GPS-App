package app.surrealar.data.export

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Hardening of the coordinate-backup import against hostile or ambiguous user-selected files.
 *
 * The import reads a file the user picks through the system document picker, so the parser is an
 * external trust boundary. Before this was hardened it used org.json's recursive tokenizer with no
 * depth, size or duplicate-name bound, matching the defect class the geokit-models stabilization
 * pass fixed for GLB JSON. These tests pin the bounded behaviour.
 *
 * org.json is stubbed in plain JVM unit tests; Robolectric provides a real implementation.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CoordinateBackupBoundedJsonTest {

    private fun nested(depth: Int): String = buildString {
        append("{\"format\":\"").append(CoordinateBackup.FORMAT_ID).append("\",\"deep\":")
        repeat(depth) { append('[') }
        repeat(depth) { append(']') }
        append('}')
    }

    // ── Excessively nested JSON ────────────────────────────────────────────────

    @Test fun deeplyNestedBackupIsRejectedWithoutStackOverflow() {
        // 200_000 levels is what overflowed the recursive parser upstream.
        val raw = nested(200_000)
        val e = runCatching { CoordinateBackup.parseRoot(raw) }.exceptionOrNull()
        assertTrue("expected IllegalArgumentException, got $e", e is IllegalArgumentException)
        assertTrue("message should name the nesting bound: ${e?.message}",
            e?.message?.contains("nesting") == true)
    }

    @Test fun nestingAtTheLimitIsAcceptedAndJustOverIsNot() {
        // The root object plus (MAX_NESTING - 1) arrays sits exactly on the bound.
        assertTrue(runCatching { CoordinateBackup.parseRoot(nested(127)) }.isSuccess)
        assertTrue(runCatching { CoordinateBackup.parseRoot(nested(128)) }.isFailure)
    }

    @Test fun deeplyNestedFileIsNotMisroutedToTheLegacyArrayParser() {
        // isFullBackup must not swallow an Error and report "not a full backup", which previously
        // sent the same document through a second unbounded parse.
        val e = runCatching { CoordinateBackup.parseRoot(nested(200_000)) }.exceptionOrNull()
        assertTrue(e is IllegalArgumentException)
    }

    // ── Duplicate member names ────────────────────────────────────────────────

    @Test fun duplicateMemberNamesAreRejectedRatherThanLastWins() {
        val raw = """{"format":"${CoordinateBackup.FORMAT_ID}","coordinates":[],"coordinates":[]}"""
        val e = runCatching { CoordinateBackup.parseRoot(raw) }.exceptionOrNull()
        assertTrue("expected rejection, got $e", e is IllegalArgumentException)
        assertTrue("message should name the duplicate: ${e?.message}",
            e?.message?.contains("duplicate") == true)
    }

    @Test fun duplicateCoordinateFieldIsRejected() {
        val raw = """{"format":"${CoordinateBackup.FORMAT_ID}","coordinates":[
            {"id":"a","name":"A","latitude":1.0,"latitude":2.0,"longitude":3.0}]}"""
        assertTrue(runCatching { CoordinateBackup.parseRoot(raw) }.isFailure)
    }

    // ── Malformed and non-standard JSON ───────────────────────────────────────

    @Test fun malformedAndNonStandardJsonIsRejected() {
        val bad = listOf(
            "" to "empty",
            "{" to "truncated",
            "not json at all" to "garbage",
            "{\"a\":1}trailing" to "trailing content",
            "{'a':1}" to "single-quoted name",
            "{\"a\":1,}" to "trailing comma",
            "{\"a\":01}" to "leading zero",
            "{\"a\":1}// comment" to "line comment",
            "{\"a\":NaN}" to "non-finite literal",
            "{a:1}" to "unquoted name",
        )
        for ((raw, why) in bad) {
            assertTrue("$why should be rejected", runCatching { CoordinateBackup.parseRoot(raw) }.isFailure)
        }
    }

    @Test fun oversizedBackupTextIsRejectedBeforeParsing() {
        val raw = "{\"format\":\"x\",\"pad\":\"" + "a".repeat(CoordinateBackup.MAX_BACKUP_CHARS) + "\"}"
        val e = runCatching { CoordinateBackup.parseRoot(raw) }.exceptionOrNull()
        assertTrue("expected rejection, got $e", e is IllegalArgumentException)
    }

    // ── Valid historical backups still import (schema preserved) ──────────────

    @Test fun validFullBackupStillParses() {
        val raw = """{"format":"${CoordinateBackup.FORMAT_ID}","schemaVersion":1,"coordinates":[
            {"id":"c1","name":"Point A","latitude":41.3478,"longitude":-76.0226,"altitude":399.0,
             "timestamp":1000}]}"""
        val root = CoordinateBackup.parseRoot(raw)
        assertTrue(CoordinateBackup.isFullBackup(root))
        val result = CoordinateBackup.parse(root)
        assertEquals(1, result.coordinates.size)
        assertEquals("Point A", result.coordinates[0].name)
        assertEquals(41.3478, result.coordinates[0].latitude, 1e-9)
    }

    @Test fun legacyTopLevelArrayStillParsesThroughTheBoundedArrayPath() {
        val raw = """[{"id":"c1","name":"Legacy","latitude":41.0,"longitude":-76.0,"altitude":100.0}]"""
        // The legacy format has an array root, so the object parser must refuse it...
        assertTrue(runCatching { CoordinateBackup.parseRoot(raw) }.isFailure)
        // ...and the array entry point must accept it, with the same bounds.
        val arr = CoordinateBackup.parseRootArray(raw)
        assertEquals(1, arr.length())
        assertEquals("Legacy", arr.getJSONObject(0).getString("name"))
    }

    @Test fun legacyArrayIsAlsoDepthBounded() {
        val raw = "[" + "[".repeat(200_000) + "]".repeat(200_000) + "]"
        assertTrue(runCatching { CoordinateBackup.parseRootArray(raw) }.isFailure)
    }

    @Test fun anObjectRootIsNotAcceptedByTheArrayPathAndViceVersa() {
        assertFalse(runCatching { CoordinateBackup.parseRootArray("{\"a\":1}") }.isSuccess)
        assertFalse(runCatching { CoordinateBackup.parseRoot("[]") }.isSuccess)
    }
}
