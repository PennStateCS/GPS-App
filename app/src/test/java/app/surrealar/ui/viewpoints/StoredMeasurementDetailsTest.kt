package app.surrealar.ui.viewpoints

import io.github.pennstatecs.geokit.gnss.model.MeasurementOrigin
import org.junit.Assert.*
import org.junit.Test

class StoredMeasurementDetailsTest {
    @Test fun fixedDoesNotProveAccuracy() {
        assertEquals("RTK Fixed · accuracy unverified",StoredMeasurementDetails.quality("FIX",.02,null))
        assertEquals("RTK Fixed · accuracy unverified",StoredMeasurementDetails.quality("FIX",.02,MeasurementOrigin.DERIVED_MIXED))
        assertEquals("RTK Fixed · accuracy below target",StoredMeasurementDetails.quality("FIX",.45,MeasurementOrigin.NMEA))
        assertEquals("RTK Fixed · reported accuracy within target",StoredMeasurementDetails.quality("FIX",.02,MeasurementOrigin.NMEA))
    }
    @Test fun nonFiniteAccuracyAndHistoricalCorrectionAge() {
        assertNull(CoordinateDetailFormatter.accuracyTileText(Double.NaN))
        assertNull(CoordinateDetailFormatter.accuracyTileText(0.0))
        assertNull(CoordinateDetailFormatter.correctionFreshnessText(Double.POSITIVE_INFINITY))
        assertEquals("Stale at capture, 20.0 s old",CoordinateDetailFormatter.correctionFreshnessText(20.0))
    }
}
