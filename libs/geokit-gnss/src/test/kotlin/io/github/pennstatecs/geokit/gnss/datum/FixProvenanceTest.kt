package io.github.pennstatecs.geokit.gnss.datum

import io.github.pennstatecs.geokit.datum.Itrf2014ToNad83
import io.github.pennstatecs.geokit.gnss.model.Fix
import io.github.pennstatecs.geokit.gnss.model.Provider
import io.github.pennstatecs.geokit.gnss.model.RtkStatus
import io.github.pennstatecs.geokit.gnss.model.TimestampSource
import io.github.pennstatecs.geokit.gnss.model.withArrival
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/** Provenance-aware normalisation: same numbers as toWgs84, provenance recorded and kept, never applied twice. */
class FixProvenanceTest {
    private fun fix() = Fix(
        provider = Provider.EXTERNAL_TCP, timeUtc = Instant.parse("2026-11-24T15:00:00Z"), timestampSource = TimestampSource.GNSS_PROVIDER,
        latDeg = 41.0, lonDeg = -76.0, altEllipsoidalM = 100.0, altMslM = 133.0, geoidSeparationM = -33.0,
        hDop = 0.8, vDop = 1.0, pDop = 1.2, hAccM = 0.02, vAccM = 0.03, stdDevEastM = null, stdDevNorthM = null, stdDevUpM = null,
        rtkStatus = RtkStatus.FIX, satsUsed = 20, satsVisible = 25, diffAgeS = 1.0, speedMps = 0.0, courseDeg = 0.0,
    )

    @Test fun `NAD83 normalisation keeps the exact numbers and records source, output, epoch and transformation`() {
        val f = fix()
        val out = FixDatumNormalizer.normalize(f, FixDatum.NAD83_2011)
        assertEquals(FixDatumNormalizer.nad83ToWgs84(f), out)
        val p = out.provenance!!
        assertEquals(FixDatum.NAD83_2011, p.sourceDatum)
        assertEquals(FixDatum.ITRF2014, p.outputDatum)
        assertEquals(Itrf2014ToNad83.decimalYear(f.timeUtc.toEpochMilli()), p.coordinateEpochYear!!, 0.0)
        assertEquals(FixDatumNormalizer.NAD83_TO_WGS84, p.transformation)
        assertTrue(p.normalized)
    }

    @Test fun `ITRF2014 output is recorded as normalised without a transformation`() {
        val out = FixDatumNormalizer.normalize(fix(), FixDatum.ITRF2014)
        assertEquals(fix(), out.copy(provenance = null))
        assertEquals(FixDatum.ITRF2014, out.provenance!!.sourceDatum)
        assertNull(out.provenance!!.transformation)
        assertNull(out.provenance!!.coordinateEpochYear)
    }

    @Test fun `unknown provenance is not WGS84`() {
        assertNull(fix().provenance)
        assertNull(fix().withArrival(5).provenance!!.sourceDatum)
    }

    @Test fun `normalising twice is refused, arrival is kept, copies keep provenance`() {
        val arrived = fix().withArrival(1_234)
        val out = FixDatumNormalizer.normalize(arrived, FixDatum.NAD83_2011)
        assertEquals(1_234L, out.provenance!!.arrivalMonotonicMs)
        assertTrue(runCatching { FixDatumNormalizer.normalize(out, FixDatum.NAD83_2011) }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(runCatching { FixDatumNormalizer.toWgs84(out, FixDatum.NAD83_2011) }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(runCatching { FixDatumNormalizer.nad83ToWgs84(out) }.exceptionOrNull() is IllegalArgumentException)
        assertEquals(out.provenance, out.copy(satsUsed = 3).provenance)
        assertEquals(FixDatum.NAD83_2011, out.withArrival(9).provenance!!.sourceDatum)
    }
}
