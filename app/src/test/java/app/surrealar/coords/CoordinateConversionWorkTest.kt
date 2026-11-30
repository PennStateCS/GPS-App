package app.surrealar.coords

import io.github.pennstatecs.geokit.convert.GeodeticDatum

import io.github.pennstatecs.geokit.convert.SourcePosition

import app.surrealar.settings.model.CoordinateSystemSettings
import app.surrealar.settings.model.HorizontalSystem
import app.surrealar.settings.model.VerticalReference
import io.github.pennstatecs.geokit.geoid.Geoid18Grid
import io.github.pennstatecs.geokit.geoid.GeoidModel
import io.github.pennstatecs.geokit.geoid.GeoidModelId
import io.github.pennstatecs.geokit.geoid.GeoidResult
import io.github.pennstatecs.geokit.geoid.GlobalGeoidModels
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Work done for one displayed position plus its elevation details (Phase 3, 2026-11-28): counts geoid lookups so a
 * regression to repeated conversions is visible. Prints the counts; assertions pin the single-pass result.
 */
class CoordinateConversionWorkTest {

    private companion object {
        val grid: Geoid18Grid by lazy { Geoid18Grid.fromClasspath() }
        val egm2008: GeoidModel by lazy { GlobalGeoidModels.egm2008() }
    }

    private var geoid18Lookups = 0
    private var egmLookups = 0
    private val countingEgm = object : GeoidModel by egm2008 {
        override fun undulation(latDeg: Double, lonDeg: Double): GeoidResult { egmLookups++; return egm2008.undulation(latDeg, lonDeg) }
    }
    private val converter = CoordinateConverter({ lat, lon -> geoid18Lookups++; grid.undulation(lat, lon) }) { id ->
        if (id == GeoidModelId.EGM2008) countingEgm else null
    }
    private val src = SourcePosition(41.3477, -76.0226, 390.0, 423.0, datum = GeodeticDatum.WGS84_ITRF2014, epochYear = 2026.886)

    private fun measure(vertical: VerticalReference): Pair<Int, Int> {
        geoid18Lookups = 0; egmLookups = 0
        val s = CoordinateSystemSettings(horizontal = HorizontalSystem.UTM, vertical = vertical)
        converter.elevation(src, s)          // the default p = convert(src, s): one position + its elevation details
        return geoid18Lookups to egmLookups
    }

    @Test fun `geoid lookups for one position with its elevation details`() {
        val navd88 = measure(VerticalReference.NAVD88_GEOID18)
        val egm = measure(VerticalReference.EGM2008)
        val ell = measure(VerticalReference.ELLIPSOIDAL)
        println("WORK navd88 geoid18=${navd88.first} egm=${navd88.second}; egm2008 geoid18=${egm.first} egm=${egm.second}; " +
            "ellipsoidal geoid18=${ell.first} egm=${ell.second}")
        // Before 2026-11-28: NAVD88 1 GEOID18 lookup but 2 engine runs; EGM2008 2 EGM lookups (4 engine runs).
        assertEquals(1 to 0, navd88)
        assertEquals(0 to 1, egm)
        assertEquals(0 to 0, ell)
    }
}
