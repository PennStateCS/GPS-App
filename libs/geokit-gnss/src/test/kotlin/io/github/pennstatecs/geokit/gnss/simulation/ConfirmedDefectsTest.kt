package io.github.pennstatecs.geokit.gnss.simulation

import io.github.pennstatecs.geokit.accuracy.CartesianCovariance
import io.github.pennstatecs.geokit.gnss.nmea.NmeaWriter
import io.github.pennstatecs.geokit.gnss.nmea.parse.DefaultNmeaRegistry
import io.github.pennstatecs.geokit.gnss.nmea.sentence.GGA
import java.time.Instant
import org.junit.Assert.*
import org.junit.Test

/** Regression tests for defects confirmed in the 2026-11-29 simulation verification (each failed before its fix). */
class ConfirmedDefectsTest {
    /** Rank-2 covariance A·Aᵀ, A = [[-0.289,-1.323],[-2.415,-11.168],[0.091,0.026]] (correlation eigenvalues
     * 1.8e-16, 0.665, 2.33: PSD). CartesianCovariance accepts it; the unpivoted correlation Cholesky divided by a
     * tiny second pivot and rejected the third pivot as "not PSD". */
    @Test fun `valid rank-two covariance is factorised, not rejected`() {
        val c = CartesianCovariance(1.8338499999999998, 130.556449, 0.008957, 15.473199, -0.060696999999999994, -0.510133)
        val sim = WaypointGnss(41.0, -76.0, 100.0, 3, listOf(GnssWaypoint(0, 0.0, 0.0, 0.0)),
            GnssNoiseModel(0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0))
        val epochs = sim.epochsWithErrors(Instant.EPOCH, 3, 1000, { 4 }, { null }, emptyList(), c).toList()
        assertEquals(3, epochs.size)
    }

    /** HDOP 0.04 was written as "0.0", which the registry (DOP > 0) silently reads as absent. */
    @Test fun `positive HDOP that rounds to zero is rejected`() {
        val reg = DefaultNmeaRegistry.create(verifyChecksum = true, requireChecksum = true)
        val ok = reg.parse(NmeaWriter.gga(Instant.EPOCH, 1.0, 1.0, 4, 10, 0.05, null, null, null)) as GGA
        assertEquals(0.1, ok.hdop!!, 0.0)
        assertTrue(runCatching { NmeaWriter.gga(Instant.EPOCH, 1.0, 1.0, 4, 10, 0.04, null, null, null) }.isFailure)
    }
}
