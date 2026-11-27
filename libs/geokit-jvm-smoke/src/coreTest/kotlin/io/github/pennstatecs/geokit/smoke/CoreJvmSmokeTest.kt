package io.github.pennstatecs.geokit.smoke

import io.github.pennstatecs.geokit.convert.*
import io.github.pennstatecs.geokit.crs.CrsLookup
import io.github.pennstatecs.geokit.crs.CrsRegistry
import io.github.pennstatecs.geokit.datum.CoordinateEpoch
import io.github.pennstatecs.geokit.datum.FrameTransformationRegistry
import io.github.pennstatecs.geokit.datum.ReferenceFrame
import io.github.pennstatecs.geokit.ellipsoid.GeodeticPosition
import io.github.pennstatecs.geokit.geoid.Geoid18Grid
import io.github.pennstatecs.geokit.geoid.Geoid2022Model
import io.github.pennstatecs.geokit.geoid.Geoid2022TimeDependent
import io.github.pennstatecs.geokit.geoid.GeoidModelId
import io.github.pennstatecs.geokit.geoid.GlobalGeoidModels
import io.github.pennstatecs.geokit.validation.LatLonValidation
import org.junit.Assert.*
import org.junit.Test

/** The whole conversion pipeline on geokit-core's runtime classpath alone (bundled grids and packs included). */
class CoreJvmSmokeTest {
    private val frames = FrameTransformationRegistry.NSRS2022_BETA
    private val egm96 = GlobalGeoidModels.egm96()
    private val egm2008 = GlobalGeoidModels.egm2008()
    private val g2022 = Geoid2022TimeDependent(Geoid2022Model.bundled())
    private val pipeline = ConversionPipeline(
        GeoidLookup.of(Geoid18Grid.fromClasspath()),
        betaFrames = frames,
        globalModel = { id -> when (id) { GeoidModelId.EGM96 -> egm96; GeoidModelId.EGM2008 -> egm2008; else -> null } },
        geoid2022 = { g2022 },
    )
    private val source = SourcePosition(40.7934, -77.86, 350.0, 384.0, GeodeticDatum.WGS84_ITRF2014, 2026.886)

    @Test fun `standalone JVM converts SPCS2022 and GEOID2022 at a coordinate epoch`() {
        val zone = (CrsRegistry(frameRegistry = frames).byId("spcs2022:421001") as CrsLookup.Found).definition
        val result = pipeline.convert(source, ConversionRequest(
            HorizontalOutput.Beta(BetaTarget.StatePlane(zone)), HeightOutput.Geoid2022, allowBeta = true))
        assertNotNull(result.eastingM)
        assertNotNull(result.northingM)
        assertTrue(result.modelHeight is ModelHeight.Value)
        assertNotNull(result.heightM)
        assertEquals(source.epochYear, result.epochYear, 0.0)
    }

    @Test fun `standalone JVM runs every legacy system, datum, unit and height`() {
        for (system in listOf(TargetSystem.Geographic, TargetSystem.UtmAuto, TargetSystem.StatePlane(6562)))
            for (datum in GeodeticDatum.entries) for (unit in LengthUnit.entries) for (v in VerticalReference.entries) {
                val out = pipeline.convert(source, ConversionRequest(HorizontalOutput.Legacy(system, datum), HeightOutput.Legacy(v), unit))
                assertNotNull("$system $datum $unit $v", out.heightM)
                assertEquals(unit, out.unit)
                if (system != TargetSystem.Geographic) assertNotNull(out.easting)
            }
    }

    @Test fun `standalone JVM computes global model heights`() {
        for (id in listOf(GeoidModelId.EGM96, GeoidModelId.EGM2008)) {
            val out = pipeline.convert(source, ConversionRequest(
                HorizontalOutput.Legacy(TargetSystem.UtmAuto, GeodeticDatum.NAD83_2011), HeightOutput.Global(id)))
            val h = out.modelHeight as ModelHeight.Value
            assertEquals(id, h.model)
            assertEquals(h.ellipsoidalHeightM - h.undulationM, out.heightM!!, 0.0)
        }
    }

    @Test fun `standalone JVM beta products need explicit opt-in`() {
        val request = ConversionRequest(HorizontalOutput.Beta(BetaTarget.Geographic(ReferenceFrame.NATRF2022)),
            HeightOutput.Legacy(VerticalReference.ELLIPSOIDAL))
        assertTrue(runCatching { pipeline.convert(source, request) }.exceptionOrNull() is IllegalArgumentException)
        val out = pipeline.convert(source, request.copy(allowBeta = true))
        assertEquals(ReferenceFrame.NATRF2022, out.frame)
        assertNotNull(out.beta)
    }

    @Test fun `standalone JVM datum step and validation`() {
        val p = GeodeticPosition(40.7934, -77.86, 350.0)
        val w = GeodeticDatum.NAD83_2011.transformTo(GeodeticDatum.WGS84_ITRF2014, p, CoordinateEpoch(2026.886))
        assertNotEquals(p.latDeg, w.latDeg, 0.0)
        assertTrue(LatLonValidation.isValidLatLon(w.latDeg, w.lonDeg))
        assertFalse(LatLonValidation.isValidLatitude(91.0))
        assertTrue(LatLonValidation.isNullIsland(0.0, 0.0))
    }
}
