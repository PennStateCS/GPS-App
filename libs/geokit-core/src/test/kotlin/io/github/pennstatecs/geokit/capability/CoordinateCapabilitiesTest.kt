package io.github.pennstatecs.geokit.capability

import io.github.pennstatecs.geokit.crs.CrsCatalogId
import io.github.pennstatecs.geokit.crs.CrsRegistry
import io.github.pennstatecs.geokit.datum.CoordinateEpoch
import io.github.pennstatecs.geokit.datum.FrameTransformationRegistry
import io.github.pennstatecs.geokit.datum.FrameUnavailableReason
import io.github.pennstatecs.geokit.datum.PlateFrame2022
import io.github.pennstatecs.geokit.datum.ReferenceFrame
import io.github.pennstatecs.geokit.geoid.Geoid2022Model
import io.github.pennstatecs.geokit.geoid.GeoidAvailability
import io.github.pennstatecs.geokit.geoid.GeoidModel
import io.github.pennstatecs.geokit.geoid.GeoidModelCapability
import io.github.pennstatecs.geokit.geoid.GeoidModelInfo
import io.github.pennstatecs.geokit.geoid.GeoidResult
import io.github.pennstatecs.geokit.geoid.GeoidUnavailableReason
import io.github.pennstatecs.geokit.geoid.GlobalGeoidModels
import io.github.pennstatecs.geokit.status.ProductStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CoordinateCapabilitiesTest {

    private val epoch = CoordinateEpoch(PlateFrame2022.REFERENCE_EPOCH)
    private val frames2022 = PlateFrame2022.entries.mapNotNull { it.referenceFrame }

    // ---- frames ----

    @Test
    fun `default registry reaches the legacy frames and refuses the 2022 frames with the registry's reason`() {
        val r = FrameTransformationRegistry.DEFAULT.reachability(ReferenceFrame.WGS84_AS_ITRF2014, epoch = epoch)
        assertEquals(ReferenceFrame.entries.size, r.size)
        val nad83 = r.single { it.target == ReferenceFrame.NAD83_2011 }
        assertTrue(nad83.isReachable)
        assertEquals(ProductStatus.VERIFIED_LEGACY, nad83.status)
        assertFalse(nad83.requiresBetaOptIn)
        assertEquals(listOf(FrameTransformationRegistry.ITRF2014_TO_NAD83_2011), nad83.steps)
        assertNull(nad83.explanation)
        for (f in frames2022) {
            val x = r.single { it.target == f }
            assertFalse(x.isReachable)
            assertEquals(ProductStatus.UNAVAILABLE, x.status)
            assertEquals(FrameUnavailableReason.NOT_VERIFIED, x.unavailableReason)
            assertEquals(FrameTransformationRegistry.DEFAULT_UNAVAILABLE[f], x.explanation)
            assertTrue(x.steps.isEmpty() && x.pathDescription == null)
        }
    }

    @Test
    fun `beta registry reaches the 2022 frames through verified beta edges`() {
        val r = FrameTransformationRegistry.NSRS2022_BETA.reachability(ReferenceFrame.WGS84_AS_ITRF2014, frames2022, epoch)
        assertEquals(frames2022, r.map { it.target })
        for (x in r) {
            assertTrue(x.isReachable)
            assertEquals(ProductStatus.VERIFIED_BETA, x.status)
            assertTrue(x.requiresBetaOptIn)
            assertEquals(listOf(PlateFrame2022.DATASET_VERSION), x.datasetVersions)
            assertTrue(x.pathDescription!!.endsWith(x.target!!.displayName))
        }
    }

    @Test
    fun `reachability by id equals find by id, including unknown ids`() {
        val ids = PlateFrame2022.entries.map { it.id } + "nosuchframe"
        for (reg in listOf(FrameTransformationRegistry.DEFAULT, FrameTransformationRegistry.NSRS2022_BETA)) {
            val r = reg.reachabilityByIds(ReferenceFrame.WGS84_AS_ITRF2014.id, ids, epoch)
            assertEquals(ids, r.map { it.targetId })
            r.forEach {
                val direct = reg.find(it.sourceId, it.targetId, epoch)
                assertEquals(direct.status, it.status)
                assertEquals((direct as? io.github.pennstatecs.geokit.datum.FrameTransformationLookup.Available)?.transformation?.steps.orEmpty(), it.steps)
                assertEquals((direct as? io.github.pennstatecs.geokit.datum.FrameTransformationLookup.Unavailable)?.explanation, it.explanation)
            }
            assertEquals(FrameUnavailableReason.UNKNOWN_FRAME, r.last().unavailableReason)
            assertNull(r.last().target)
        }
    }

    // ---- CRS catalogs ----

    @Test
    fun `catalog capability distinguishes defined and operational definitions`() {
        val default = CrsRegistry.DEFAULT
        val utm = default.catalog(CrsCatalogId.UTM)
        assertEquals(120, utm.definedCount)
        assertEquals(120, utm.operationalCount)
        assertEquals(ProductStatus.VERIFIED_LEGACY, utm.productStatus)
        assertFalse(utm.requiresBetaOptIn)
        assertEquals(listOf(ReferenceFrame.WGS84_AS_ITRF2014), utm.operationalFrames)

        val spcs2022 = default.catalog(CrsCatalogId.SPCS2022)
        assertTrue(spcs2022.definedCount > 0)
        assertEquals(0, spcs2022.operationalCount)
        assertEquals(ProductStatus.UNAVAILABLE, spcs2022.productStatus)
        assertFalse(spcs2022.requiresBetaOptIn)
        assertTrue(spcs2022.operationalFrames.isEmpty())
        assertTrue(spcs2022.explanation != null)

        val beta = CrsRegistry(frameRegistry = FrameTransformationRegistry.NSRS2022_BETA).catalog(CrsCatalogId.SPCS2022)
        assertEquals(spcs2022.definedCount, beta.definedCount)
        assertEquals(beta.entries.count { it.operational }, beta.operationalCount)
        assertTrue(beta.operationalCount > 0)
        assertEquals(ProductStatus.VERIFIED_BETA, beta.productStatus)
        assertTrue(beta.requiresBetaOptIn)
        assertTrue(beta.operationalFrames.isNotEmpty() && beta.operationalFrames.all { it in frames2022 })
    }

    // ---- geoid models ----

    private class FakeModel(override val info: GeoidModelInfo, override val availability: GeoidAvailability, private val covered: Boolean) : GeoidModel {
        override fun covers(latDeg: Double, lonDeg: Double): Boolean = covered
        override fun undulation(latDeg: Double, lonDeg: Double): GeoidResult =
            GeoidResult.Unavailable(GeoidUnavailableReason.LOAD_FAILED, info.id, "fake")
        override fun verticalDatumName(latDeg: Double, lonDeg: Double): String = info.verticalDatum
    }

    @Test
    fun `metadata alone never reports data as supplied`() {
        val c = GeoidModelCapability.known(Geoid2022Model.INFO)
        assertFalse(c.dataSupplied)
        assertNull(c.availability)
        assertNull(c.coversLocation)
        assertEquals(ProductStatus.VERIFIED_BETA, c.status)
        assertTrue(c.isVerified && c.requiresBetaOptIn)
        assertFalse(c.usable)
    }

    @Test
    fun `supplied models report availability and coverage without loading`() {
        val geoid18 = GlobalGeoidModels.geoid18()
        val inPa = GeoidModelCapability.of(geoid18, 40.79, -77.86)
        assertTrue(inPa.dataSupplied)
        assertEquals(GeoidAvailability.NOT_LOADED, inPa.availability)   // covers() and availability never load
        assertEquals(true, inPa.coversLocation)
        assertTrue(inPa.usable)
        assertFalse(inPa.requiresBetaOptIn)
        val inEurope = GeoidModelCapability.of(geoid18, 48.0, 11.0)
        assertEquals(false, inEurope.coversLocation)
        assertFalse(inEurope.usable)
        assertEquals(GeoidAvailability.NOT_LOADED, geoid18.availability)

        val failed = GeoidModelCapability.of(FakeModel(Geoid2022Model.INFO, GeoidAvailability.FAILED, true))
        assertNull(failed.coversLocation)
        assertFalse(failed.usable)
    }

    // ---- report ----

    @Test
    fun `report without opt-in has no beta products and keeps the frame registry of the CRS registry`() {
        val r = CoordinateCapabilities.discover(knownGeoids = listOf(Geoid2022Model.INFO))
        assertFalse(r.hasBetaProducts)
        assertEquals(CrsCatalogId.entries, r.crsCatalogs.map { it.catalog.id })
        assertTrue(r.crsCatalogs.all { it.atLocation == null })
        assertTrue(r.frames.filter { it.target in frames2022 }.none { it.isReachable })
        assertFalse(r.geoidModels.single().dataSupplied)
    }

    @Test
    fun `report with the beta registry and a location`() {
        val crs = CrsRegistry(frameRegistry = FrameTransformationRegistry.NSRS2022_BETA)
        val r = CoordinateCapabilities.discover(crs, geoidModels = listOf(GlobalGeoidModels.geoid18()), latDeg = 40.79, lonDeg = -77.86)
        assertTrue(r.hasBetaProducts)
        assertTrue(r.frames.filter { it.target in frames2022 }.all { it.requiresBetaOptIn })
        val spcs83 = r.crsCatalogs.single { it.catalog.id == CrsCatalogId.SPCS83 }
        assertTrue(spcs83.atLocation!!.isNotEmpty() && spcs83.atLocation!!.all { it.name.startsWith("Pennsylvania") })
        val spcs2022 = r.crsCatalogs.single { it.catalog.id == CrsCatalogId.SPCS2022 }
        assertTrue(spcs2022.atLocation!!.isNotEmpty())
        assertEquals(ProductStatus.VERIFIED_BETA, spcs2022.status)
        assertEquals(true, r.geoidModels.single().coversLocation)
        assertEquals(40.79, r.latDeg!!, 0.0)
        // A partial location is no location.
        val partial = CoordinateCapabilities.discover(crs, latDeg = 40.79)
        assertNull(partial.latDeg)
        assertTrue(partial.crsCatalogs.all { it.atLocation == null })
    }
}
