package io.github.pennstatecs.geokit.gnss.time

import io.github.pennstatecs.geokit.gnss.bus.adapters.NmeaFuser
import io.github.pennstatecs.geokit.gnss.model.Fix
import io.github.pennstatecs.geokit.gnss.model.Provider
import io.github.pennstatecs.geokit.gnss.model.RtkStatus
import io.github.pennstatecs.geokit.gnss.model.TimestampSource
import io.github.pennstatecs.geokit.gnss.nmea.parse.DefaultNmeaRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class HostClockOffsetTest {

    private fun fix(src: TimestampSource, timeMs: Long = 1_000_000L) = Fix(
        provider = Provider.EXTERNAL_TCP, timeUtc = Instant.ofEpochMilli(timeMs), timestampSource = src,
        latDeg = 1.0, lonDeg = 2.0, altEllipsoidalM = null, altMslM = null, geoidSeparationM = null,
        hDop = null, vDop = null, pDop = null, hAccM = null, vAccM = null,
        stdDevEastM = null, stdDevNorthM = null, stdDevUpM = null, rtkStatus = RtkStatus.FIX,
        satsUsed = null, satsVisible = null, diffAgeS = null, speedMps = null, courseDeg = null,
    )

    @Test fun `GNSS-timed observations give host minus GNSS time`() {
        assertEquals(HostClockObservation.Measured(TimestampSource.NMEA_ZDA, 2_500L),
            HostClockOffset.observe(fix(TimestampSource.NMEA_ZDA), 1_002_500L))
        assertEquals(HostClockObservation.Measured(TimestampSource.GNSS_PROVIDER, -300L),
            HostClockOffset.observe(Instant.ofEpochMilli(1_000_000L), TimestampSource.GNSS_PROVIDER, 999_700L))
        assertEquals(HostClockObservation.Measured(TimestampSource.NMEA_ZDA, 0L),
            HostClockOffset.observe(fix(TimestampSource.NMEA_ZDA), 1_000_000L))
    }

    @Test fun `device-derived and unknown timestamps make no offset claim`() {
        for (src in listOf(TimestampSource.DEVICE, TimestampSource.UNKNOWN)) {
            assertEquals(HostClockObservation.Untrusted(src), HostClockOffset.observe(fix(src), 9_999_999L))
            assertFalse(HostClockOffset.isGnssTime(src))
        }
        assertTrue(HostClockOffset.isGnssTime(TimestampSource.NMEA_ZDA))
        assertTrue(HostClockOffset.isGnssTime(TimestampSource.GNSS_PROVIDER))
    }

    @Test fun `a GGA without a receiver date is device-derived`() {
        val fixes = mutableListOf<Fix>()
        val fuser = NmeaFuser(Provider.EXTERNAL_TCP, DefaultNmeaRegistry.create(), onFix = { fixes += it }, onGsv = {})
        fuser.accept("\$GNGGA,123519,4807.038,N,01131.000,E,1,08,0.9,545.4,M,46.9,M,,*59")
        fuser.flush()
        val f = fixes.single()
        assertEquals(TimestampSource.DEVICE, f.timestampSource)
        assertTrue(HostClockOffset.observe(f, System.currentTimeMillis()) is HostClockObservation.Untrusted)
    }
}
