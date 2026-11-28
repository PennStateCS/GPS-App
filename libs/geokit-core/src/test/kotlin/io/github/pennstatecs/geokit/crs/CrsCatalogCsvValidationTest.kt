package io.github.pennstatecs.geokit.crs

import io.github.pennstatecs.geokit.status.ProductStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Line-level validation rules of [CrsCatalogCsv] as documented in its KDoc: bad lines are skipped with a
 * problem, never thrown; unusable-but-representable entries load non-operational with a reason.
 */
class CrsCatalogCsvValidationTest {

    private val tm = "tm,lat_0=0;lon_0=-77;k_0=0.9996;x_0=500000;y_0=0"
    private fun v2(
        zone: String = "Z1", epsg: String = "", name: String = "Zone", frame: String = "nad83-2011",
        methodAndParams: String = tm, unit: String = "metre", bounds: String = "-80,39,-74,42",
        dataset: String = "ds", verified: String = "test", status: String = "verified_beta", aliases: String = "",
    ) = "$zone,$epsg,$name,$frame,$methodAndParams,$unit,$bounds,$dataset,$verified,$status,$aliases"

    private fun parse(vararg lines: String) =
        CrsCatalogCsv.parse((listOf(CrsCatalogCsv.HEADER_V2) + lines).joinToString("\n"), CrsCatalogId.SPCS2022)

    @Test
    fun `valid v2 line is operational with status and aliases`() {
        val r = parse(v2(aliases = " ABC ; ; Special use "))
        assertTrue(r.problems.toString(), r.problems.isEmpty())
        val d = r.entries.single()
        assertTrue(d.statusNote, d.operational)
        assertEquals(ProductStatus.VERIFIED_BETA, d.declaredStatus)
        assertEquals(listOf("ABC", "Special use"), d.aliases)
        assertEquals("spcs2022:Z1", d.id)
        assertEquals("verified by test", d.statusNote)
    }

    @Test
    fun `lines that cannot be represented are skipped with a problem`() {
        val cases = listOf(
            "zone_code" to v2(zone = ""), "zone_code" to v2(zone = "A B"),
            "epsg" to v2(epsg = "x12"), "epsg" to v2(epsg = "0"), "epsg" to v2(epsg = "-5"),
            "name is required" to v2(name = ""), "unknown frame" to v2(frame = "nad27"),
            "key=number" to v2(methodAndParams = "tm,lat_0=0;=5"), "key=number" to v2(methodAndParams = "tm,lat_0=abc"),
            "key=number" to v2(methodAndParams = "tm,lat_0"), "key=number" to v2(methodAndParams = "tm,lat_0=NaN"),
            "four numbers" to v2(bounds = "-80,39,x,42"), "four numbers" to v2(bounds = "-80,39,Infinity,42"),
            "out of range" to v2(bounds = "-80,43,-74,42"), "out of range" to v2(bounds = "-80,-91,-74,42"),
            "out of range" to v2(bounds = "-80,39,-74,91"), "out of range" to v2(bounds = "-181,39,-74,42"),
            "out of range" to v2(bounds = "181,39,-74,42"), "out of range" to v2(bounds = "-80,39,-181,42"),
            "out of range" to v2(bounds = "-80,39,181,42"),
            "columns" to "Z1,,Zone,\"unclosed,tm",
        )
        for ((expected, line) in cases) {
            val r = parse(line)
            assertTrue(line, r.entries.isEmpty())
            assertEquals(line, 1, r.problems.size)
            assertTrue("$line -> ${r.problems}", r.problems[0].contains(expected))
            assertTrue(r.problems[0].startsWith("line 2"))
        }
    }

    @Test
    fun `unusable entries load non-operational with every reason`() {
        val r = parse(v2(zone = "U1", unit = "us-ft", status = "draft", verified = ""))
        val d = r.entries.single()
        assertFalse(d.operational)
        val note = d.statusNote!!
        assertTrue(note, note.contains("no verified test vectors"))
        assertTrue(note, note.contains("unsupported unit \"us-ft\""))
        assertTrue(note, note.contains("unknown status \"draft\""))
        assertEquals(ProductStatus.UNAVAILABLE, d.declaredStatus)
        assertEquals(CrsUnit.METRE, d.unit)

        val unavailable = parse(v2(zone = "U2", status = "UNAVAILABLE")).entries.single()
        assertFalse(unavailable.operational)
        assertTrue(unavailable.statusNote!!.contains("catalog status is unavailable"))
        assertEquals(ProductStatus.UNAVAILABLE, unavailable.declaredStatus)

        val degree = parse(v2(zone = "U3", unit = "degree")).entries.single()
        assertFalse(degree.operational)
        assertEquals(CrsUnit.DEGREE, degree.unit)
    }

    @Test
    fun `empty or legacy status means verified legacy`() {
        val a = parse(v2(zone = "L1", status = "")).entries.single()
        val b = parse(v2(zone = "L2", status = "Verified_Legacy")).entries.single()
        assertEquals(ProductStatus.VERIFIED_LEGACY, a.declaredStatus)
        assertEquals(ProductStatus.VERIFIED_LEGACY, b.declaredStatus)
        assertTrue(a.operational && b.operational)
    }

    @Test
    fun `v1 header lines have no status and aliases`() {
        val line = "Z1,,Zone,nad83-2011,$tm,metre,-80,39,-74,42,ds,test"
        val r = CrsCatalogCsv.parse("${CrsCatalogCsv.HEADER}\n$line\n", CrsCatalogId.SPCS2022)
        val d = r.entries.single()
        assertEquals(ProductStatus.VERIFIED_LEGACY, d.declaredStatus)
        assertTrue(d.aliases.isEmpty())
        // A v2-width line under a v1 header is the wrong column count.
        val r2 = CrsCatalogCsv.parse("${CrsCatalogCsv.HEADER}\n${v2()}\n", CrsCatalogId.SPCS2022)
        assertTrue(r2.entries.isEmpty())
        assertTrue(r2.problems.single().contains("expected 13 columns"))
    }

    @Test
    fun `blank dataset becomes unspecified and an EPSG code becomes the id`() {
        val d = parse(v2(epsg = "6565", dataset = " ")).entries.single()
        assertEquals("EPSG:6565", d.id)
        assertEquals(6565, d.epsg)
        assertEquals("unspecified", d.dataset)
    }

    @Test
    fun `splitCsv handles quotes, escaped quotes, empty fields and unclosed quotes`() {
        assertEquals(listOf("a", "b,c", "d\"e", ""), CrsCatalogCsv.splitCsv("a,\"b,c\",\"d\"\"e\","))
        assertEquals(listOf(""), CrsCatalogCsv.splitCsv(""))
        assertEquals(listOf("x\"", "y"), CrsCatalogCsv.splitCsv("\"x\"\"\",y"))
        assertNull(CrsCatalogCsv.splitCsv("a,\"b"))
    }

    @Test
    fun `missing classpath resource gives one problem and no entries`() {
        val r = CrsCatalogCsv.fromClasspath("crs/does_not_exist.csv", CrsCatalogId.SPCS2022)
        assertTrue(r.entries.isEmpty())
        assertEquals(listOf("resource crs/does_not_exist.csv not found"), r.problems)
    }

    @Test
    fun `pending frame ids are listed`() {
        assertEquals(setOf("patrf2022", "catrf2022", "matrf2022"), CrsCatalogCsv.PENDING_FRAME_IDS)
    }
}
