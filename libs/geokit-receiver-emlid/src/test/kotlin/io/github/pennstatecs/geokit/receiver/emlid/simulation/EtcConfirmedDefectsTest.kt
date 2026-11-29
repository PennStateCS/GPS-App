package io.github.pennstatecs.geokit.receiver.emlid.simulation

import io.github.pennstatecs.geokit.receiver.emlid.nmea.EtcNotification
import io.github.pennstatecs.geokit.receiver.emlid.nmea.EtcStateCode
import java.time.Instant
import org.junit.Assert.*
import org.junit.Test

/** Regression tests for ETC generation defects confirmed 2026-11-29 (each failed before its fix). */
class EtcConfirmedDefectsTest {
    /** Double.toString wrote small/large values in scientific notation ("5.0E-4"), not an NMEA decimal field. */
    @Test fun `ETC numbers are plain decimals`() {
        val etc = SyntheticEtc(EtcStateCode.COMPENSATING, EtcNotification.NONE, 1e-4, 359.5, 0.0005, 5e-4, 1.0e7, 12345678.5)
        val line = EmlidEtcWriter.etc(Instant.parse("2026-11-28T19:38:28.80Z"), etc)
        assertEquals("\$GNETC,193828.80,30,00,0.00010,359.5,0.00050,0.00050,10000000,12345678.5", line.substringBefore('*'))
    }
}
