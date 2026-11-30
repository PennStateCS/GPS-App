package app.surrealar.domain.model

import io.github.pennstatecs.geokit.gnss.capture.CaptureMeasurementSummary
import io.github.pennstatecs.geokit.gnss.model.MeasurementOrigin
import org.junit.Assert.*
import org.junit.Test

class MeasurementSummaryCodecTest {
    private val summary = CaptureMeasurementSummary(2,1,0,2,0,1,0,MeasurementOrigin.NMEA,null)

    @Test fun roundTripAndLegacy() {
        val encoded = MeasurementSummaryCodec.encode(summary)
        assertEquals(summary,MeasurementSummaryCodec.decode(encoded,3))
        assertNull(MeasurementSummaryCodec.decode(null,3))
        assertNull(MeasurementSummaryCodec.decode(encoded,null))
    }

    @Test fun rejectsMalformedAndInconsistentSummaries() {
        val encoded = MeasurementSummaryCodec.encode(summary)
        assertNull(MeasurementSummaryCodec.decode(encoded,2))
        assertNull(MeasurementSummaryCodec.decode(encoded.replace("\"heightNmea\":2","\"heightNmea\":-1"),3))
        assertNull(MeasurementSummaryCodec.decode(encoded.replace("\"geoidNmea\":2","\"geoidNmea\":3"),3))
        assertNull(MeasurementSummaryCodec.decode("{}",3))
        assertNull(MeasurementSummaryCodec.decode("x".repeat(2049),3))
    }

    @Test fun derivedAndUnknownAccuracyOriginsSurviveSerialization() {
        val derived=summary.copy(lastHorizontalAccuracy=MeasurementOrigin.DERIVED_MIXED,
            lastVerticalAccuracy=MeasurementOrigin.UNKNOWN)
        val encoded=MeasurementSummaryCodec.encode(derived)
        assertEquals(derived,MeasurementSummaryCodec.decode(encoded,3))
        val missing=summary.copy(lastHorizontalAccuracy=null,lastVerticalAccuracy=null)
        assertEquals(missing,MeasurementSummaryCodec.decode(MeasurementSummaryCodec.encode(missing),3))
        assertNull(MeasurementSummaryCodec.decode(encoded.replace("DERIVED_MIXED","unsupported"),3))
    }

}
