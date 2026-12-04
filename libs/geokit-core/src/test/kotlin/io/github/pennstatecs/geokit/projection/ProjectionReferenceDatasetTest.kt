package io.github.pennstatecs.geokit.projection

import io.github.pennstatecs.geokit.crs.CrsCatalogCsv
import io.github.pennstatecs.geokit.ellipsoid.Ellipsoid
import io.github.pennstatecs.geokit.ellipsoid.GeodeticPosition
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/** Checks every row of reference/projection_references.csv and that each row carries its provenance. */
class ProjectionReferenceDatasetTest {
    private val header = listOf("id", "source", "source_kind", "access", "crs", "ellipsoid", "method", "lat", "lon", "h_m", "kind",
        "out1", "out2", "out3", "tolerance_m", "notes")
    private val lines = File("src/test/resources/reference/projection_references.csv").readLines().filter { it.isNotBlank() && !it.startsWith("#") }

    @Test fun `every row has provenance and passes`() {
        assertEquals(header, CrsCatalogCsv.splitCsv(lines.first()))
        val rows = lines.drop(1).map { CrsCatalogCsv.splitCsv(it)!!.let { c -> header.zip(c).toMap() } }
        assertTrue(rows.size >= 4)
        assertEquals(rows.size, rows.map { it["id"] }.toSet().size)
        for (r in rows) {
            val id = r.getValue("id")
            for (k in listOf("source", "source_kind", "access", "crs", "ellipsoid", "method", "tolerance_m")) assertTrue("$id: $k", r.getValue(k).isNotBlank())
            assertTrue(id, r.getValue("source_kind") in setOf("AUTHORITATIVE_SERVICE", "AUTHORITATIVE_PUBLISHED", "INDEPENDENT_IMPLEMENTATION"))
            // A row may not claim authority without saying when the value was obtained.
            if (r.getValue("source_kind").startsWith("AUTHORITATIVE")) assertTrue(id, Regex("""\d{4}-\d{2}-\d{2}""").containsMatchIn(r.getValue("access")))
            val tol = r.getValue("tolerance_m").toDouble(); assertTrue(id, tol > 0 && tol <= 0.01)
            val lat = r.getValue("lat").toDouble(); val lon = r.getValue("lon").toDouble(); val h = r.getValue("h_m").toDouble()
            val got: List<Double> = when (r.getValue("kind")) {
                "grid" -> {
                    val crs = r.getValue("crs")
                    val p = when {
                        crs.startsWith("EPSG:") -> SpcsZones.byEpsg(crs.substringAfter("EPSG:").substringBefore(' ').toInt())!!.projection.forward(lat, lon)
                        crs.startsWith("UTM zone") -> Utm.forward(lat, lon).let { u -> assertEquals(id, crs.substringAfter("UTM zone ").takeWhile { it.isDigit() }.toInt(), u.zone); u.eastingM to u.northingM }
                        else -> { fail("$id: unknown grid $crs"); error("") }
                    }
                    listOf(p.first, p.second)
                }
                "ecef" -> Ellipsoid.GRS80.toEcef(GeodeticPosition(lat, lon, h)).let { listOf(it.xM, it.yM, it.zM) }
                else -> { fail("$id: unknown kind"); error("") }
            }
            val want = listOf("out1", "out2", "out3").map { r.getValue(it) }.filter { it.isNotBlank() }.map { it.toDouble() }
            assertEquals(id, want.size, got.size)
            for (i in want.indices) assertEquals("$id component $i", want[i], got[i], tol)
        }
    }
}
