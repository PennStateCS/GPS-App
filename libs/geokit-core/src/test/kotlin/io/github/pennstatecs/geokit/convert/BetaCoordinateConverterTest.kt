package io.github.pennstatecs.geokit.convert

import io.github.pennstatecs.geokit.crs.CrsLookup
import io.github.pennstatecs.geokit.crs.CrsRegistry
import io.github.pennstatecs.geokit.datum.CoordinateEpoch
import io.github.pennstatecs.geokit.datum.FrameTransformationLookup
import io.github.pennstatecs.geokit.datum.FrameTransformationRegistry
import io.github.pennstatecs.geokit.datum.ReferenceFrame
import io.github.pennstatecs.geokit.ellipsoid.GeodeticPosition
import org.junit.Assert.*
import org.junit.Test

class BetaCoordinateConverterTest {
    private val frames = FrameTransformationRegistry.NSRS2022_BETA
    private val converter = BetaCoordinateConverter(frames)
    private val registry = CrsRegistry(frameRegistry = frames)
    private val source = SourcePosition(40.7934, -77.86, 350.0, null, GeodeticDatum.WGS84_ITRF2014, 2026.886)

    @Test fun `four frames and multiple epochs match registry bit for bit`() {
        for (frame in listOf(ReferenceFrame.NATRF2022, ReferenceFrame.PATRF2022, ReferenceFrame.CATRF2022, ReferenceFrame.MATRF2022)) {
            for (epoch in listOf(2014.5, 2020.0, 2026.886)) {
                for (datum in GeodeticDatum.entries) {
                    val s = source.copy(datum = datum, epochYear = epoch)
                    val expected = (frames.find(datum.frame, frame, CoordinateEpoch(epoch)) as FrameTransformationLookup.Available)
                        .apply(GeodeticPosition(s.latDeg, s.lonDeg, s.ellipsoidalHeightM!!))
                    val out = converter.convert(s, BetaTarget.Geographic(frame), true)
                    assertEquals(expected.latDeg, out.latDeg, 0.0)
                    assertEquals(expected.lonDeg, out.lonDeg, 0.0)
                    assertEquals(expected.heightM, out.ellipsoidalHeightM!!, 0.0)
                    assertEquals(epoch, out.epochYear, 0.0)
                    assertTrue(out.transformationDatasets.isNotEmpty())
                    assertNull(out.eastingM)
                }
            }
        }
    }

    @Test fun `SPCS2022 uses zone frame and projection and preserves absent height`() {
        for (id in listOf("421001", "150001", "720001", "660001")) {
            val zone = (registry.byId("spcs2022:$id") as CrsLookup.Found).definition
            val out = converter.convert(source.copy(ellipsoidalHeightM = null), BetaTarget.StatePlane(zone), true)
            val expected = (frames.find(source.datum.frame, zone.frame!!, CoordinateEpoch(source.epochYear)) as FrameTransformationLookup.Available)
                .apply(GeodeticPosition(source.latDeg, source.lonDeg, 0.0))
            val grid = zone.forward(expected.latDeg, expected.lonDeg)
            assertEquals(grid.first, out.eastingM!!, 0.0)
            assertEquals(grid.second, out.northingM!!, 0.0)
            assertEquals(!zone.areaOfUse.contains(expected.latDeg, expected.lonDeg), out.outsideZone)
            assertNull(out.ellipsoidalHeightM)
            assertSame(zone, out.zone)
        }
    }

    @Test fun `beta and unsupported frames and zones fail explicitly`() {
        val target = BetaTarget.Geographic(ReferenceFrame.NATRF2022)
        assertTrue(runCatching { converter.convert(source, target, false) }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(runCatching { BetaCoordinateConverter(FrameTransformationRegistry.DEFAULT).convert(source, target, true) }.exceptionOrNull() is IllegalStateException)
        assertTrue(runCatching { converter.convert(source, BetaTarget.Geographic(ReferenceFrame.ITRF2020), true) }.exceptionOrNull() is IllegalArgumentException)
        val legacyZone = (registry.byEpsg(6562) as CrsLookup.Found).definition
        assertTrue(runCatching { converter.convert(source, BetaTarget.StatePlane(legacyZone), true) }.exceptionOrNull() is IllegalArgumentException)
    }
}
