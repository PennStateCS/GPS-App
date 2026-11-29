package io.github.pennstatecs.geokit.convert

import io.github.pennstatecs.geokit.datum.CoordinateEpoch
import io.github.pennstatecs.geokit.ellipsoid.GeodeticPosition
import org.junit.Assert.assertEquals
import org.junit.Test

/** The Java-friendly epoch facade is exactly the Kotlin value-class path. */
class EpochsTest {
    @Test fun `transform equals transformTo bit for bit`() {
        val p = GeodeticPosition(40.7934, -77.86, 350.0)
        val k = GeodeticDatum.WGS84_ITRF2014.transformTo(GeodeticDatum.NAD83_2011, p, CoordinateEpoch(2026.886))
        val j = Epochs.transform(GeodeticDatum.WGS84_ITRF2014, GeodeticDatum.NAD83_2011, p, 2026.886)
        assertEquals(k.latDeg.toRawBits(), j.latDeg.toRawBits())
        assertEquals(k.lonDeg.toRawBits(), j.lonDeg.toRawBits())
        assertEquals(k.heightM.toRawBits(), j.heightM.toRawBits())
    }

    @Test fun `epoch from Unix milliseconds matches CoordinateEpoch`() {
        val ms = 1_795_000_000_000L
        assertEquals(CoordinateEpoch.fromEpochMillis(ms).decimalYear, Epochs.decimalYearFromEpochMillis(ms), 0.0)
    }
}
