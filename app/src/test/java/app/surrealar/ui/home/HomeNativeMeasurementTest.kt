package app.surrealar.ui.home

import app.surrealar.domain.model.LocationSourceType
import app.surrealar.gnss.format.GnssStatusFormatter
import app.surrealar.receiver.selection.LiveSourceKind
import app.surrealar.receiver.selection.LiveSourceState
import app.surrealar.ui.settings.receiver.ReceiverUiFixtures
import io.github.pennstatecs.geokit.gnss.model.Provider
import org.junit.Assert.*
import org.junit.Test

class HomeNativeMeasurementTest {
    @Test fun snapshotKeepsAxisDeviations() {
        val fix=ReceiverUiFixtures.fix().copy(stdDevEastM=.01,stdDevNorthM=.02,stdDevUpM=999.0)
        val snapshot=FixSnapshots.of(fix)
        assertEquals(.01,snapshot.stdLonM!!,0.0)
        assertEquals(.02,snapshot.stdLatM!!,0.0)
        assertEquals(999.0,snapshot.stdAltM!!,0.0)
    }
    @Test fun onlyAttributedValidObservationIsAccepted() {
        val fix=ReceiverUiFixtures.fix(provider=Provider.INTERNAL)
        val live=LiveSourceState(LiveSourceKind.DEVICE,fix)
        assertSame(fix,HomeAttributedFix.select(fix,LocationSourceType.INTERNAL,live))
        assertNull(HomeAttributedFix.select(fix,LocationSourceType.EXTERNAL,live))
        assertNull(HomeAttributedFix.select(fix.copy(),LocationSourceType.INTERNAL,live))
        assertNull(HomeAttributedFix.select(fix,LocationSourceType.INTERNAL,LiveSourceState()))
        val invalid=fix.copy(latDeg=Double.NaN)
        assertNull(HomeAttributedFix.select(invalid,LocationSourceType.INTERNAL,live.copy(fix=invalid)))
    }
    @Test fun satelliteCountsKeepUnknownAndZeroDistinct() {
        assertEquals("27 used",GnssStatusFormatter.satelliteCounts(0,0,27,null).compact())
        assertEquals("35 visible",GnssStatusFormatter.satelliteCounts(0,0,null,35).compact())
        assertEquals("0/35",GnssStatusFormatter.satelliteCounts(0,0,0,35).compact())
        assertEquals("27 used",GnssStatusFormatter.satelliteCounts(0,0,27,20).compact())
        assertNull(GnssStatusFormatter.satelliteCounts(0,0,null,null).compact())
    }
}
