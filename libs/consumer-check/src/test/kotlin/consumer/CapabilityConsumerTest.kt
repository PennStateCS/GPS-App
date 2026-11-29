package consumer

import io.github.pennstatecs.geokit.capability.CoordinateCapabilities
import io.github.pennstatecs.geokit.crs.CrsCatalogId
import io.github.pennstatecs.geokit.crs.CrsRegistry
import io.github.pennstatecs.geokit.datum.FrameTransformationRegistry
import io.github.pennstatecs.geokit.datum.ReferenceFrame
import io.github.pennstatecs.geokit.geoid.Geoid2022Model
import io.github.pennstatecs.geokit.geoid.GlobalGeoidModels
import io.github.pennstatecs.geokit.status.ProductStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** An outside project asking the published geokit-core what it can do (without and with beta opt-in). */
class CapabilityConsumerTest {

    @Test
    fun `default configuration offers no beta products`() {
        val report = CoordinateCapabilities.discover(knownGeoids = listOf(Geoid2022Model.INFO))
        assertFalse(report.hasBetaProducts)
        val natrf = report.frames.single { it.target == ReferenceFrame.NATRF2022 }
        assertFalse(natrf.isReachable)
        assertTrue(natrf.explanation!!.isNotBlank())
        val spcs2022 = report.crsCatalogs.single { it.catalog.id == CrsCatalogId.SPCS2022 }
        assertEquals(0, spcs2022.catalog.operationalCount)
        assertTrue(spcs2022.catalog.definedCount > 0)
        assertFalse(report.geoidModels.single().dataSupplied)   // metadata is not data
    }

    @Test
    fun `beta opt-in and a supplied model at a location`() {
        val crs = CrsRegistry(frameRegistry = FrameTransformationRegistry.NSRS2022_BETA)
        val report = CoordinateCapabilities.discover(crs, geoidModels = listOf(GlobalGeoidModels.egm96()), latDeg = 40.79, lonDeg = -77.86)
        assertTrue(report.hasBetaProducts)
        val natrf = report.frames.single { it.target == ReferenceFrame.NATRF2022 }
        assertEquals(ProductStatus.VERIFIED_BETA, natrf.status)
        assertTrue(natrf.requiresBetaOptIn)
        val egm96 = report.geoidModels.single()
        assertTrue(egm96.dataSupplied && egm96.coversLocation == true && egm96.usable)
    }
}
