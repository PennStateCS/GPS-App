package io.github.pennstatecs.geokit.convert

import io.github.pennstatecs.geokit.datum.FrameTransformationRegistry
import io.github.pennstatecs.geokit.datum.ReferenceFrame
import io.github.pennstatecs.geokit.geoid.Geoid18Grid
import io.github.pennstatecs.geokit.geoid.Geoid2022Model
import io.github.pennstatecs.geokit.geoid.Geoid2022TimeDependent
import io.github.pennstatecs.geokit.geoid.GeoidModelId
import io.github.pennstatecs.geokit.geoid.GlobalGeoidModels
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** PipelineCoordinate.heightDetail: h, its frame, N and the model behind the final height, from the one calculation. */
class HeightDetailTest {
    private companion object {
        val grid by lazy { Geoid18Grid.fromClasspath() }
        val egm2008 by lazy { GlobalGeoidModels.egm2008() }
        val g2022 by lazy { Geoid2022TimeDependent(Geoid2022Model.bundled()) }
    }
    private val pipeline = ConversionPipeline(GeoidLookup.of(grid), betaFrames = FrameTransformationRegistry.NSRS2022_BETA,
        globalModel = { if (it == GeoidModelId.EGM2008) egm2008 else null }, geoid2022 = { g2022 })
    private val src = SourcePosition(40.7934, -77.86, 350.0, 384.0, GeodeticDatum.WGS84_ITRF2014, 2026.886)
    private fun legacy(v: VerticalReference, datum: GeodeticDatum = GeodeticDatum.WGS84_ITRF2014) =
        ConversionRequest(HorizontalOutput.Legacy(TargetSystem.UtmAuto, datum), HeightOutput.Legacy(v))

    @Test fun `GEOID18 reports the NAD83 h and the N actually used, whatever the horizontal frame`() {
        val out = pipeline.convert(src, legacy(VerticalReference.GEOID18_ORTHOMETRIC))
        val d = out.heightDetail!!
        assertEquals("horizontal in WGS84", ReferenceFrame.WGS84_AS_ITRF2014, out.frame)
        assertEquals("height from the NAD83(2011) h", GeodeticDatum.NAD83_2011.frame, d.ellipsoidalFrame)
        assertEquals(GeoidModelId.GEOID18, d.geoidModel)
        assertEquals(out.heightM!!.toRawBits(), (d.ellipsoidalHeightM!! - d.undulationM!!).toRawBits())
        val nad = GeodeticDatum.WGS84_ITRF2014.transformTo(GeodeticDatum.NAD83_2011,
            io.github.pennstatecs.geokit.ellipsoid.GeodeticPosition(src.latDeg, src.lonDeg, 350.0),
            io.github.pennstatecs.geokit.datum.CoordinateEpoch(src.epochYear))
        assertEquals(nad.heightM, d.ellipsoidalHeightM!!, 0.0)
        assertEquals(grid.undulation(nad.latDeg, nad.lonDeg)!!, d.undulationM!!, 0.0)
    }

    @Test fun `ellipsoidal height is the output frame's h`() {
        val out = pipeline.convert(src, legacy(VerticalReference.ELLIPSOIDAL, GeodeticDatum.NAD83_2011))
        assertEquals(out.heightM, out.heightDetail!!.ellipsoidalHeightM)
        assertEquals(GeodeticDatum.NAD83_2011.frame, out.heightDetail!!.ellipsoidalFrame)
        assertNull(out.heightDetail!!.undulationM)
    }

    @Test fun `EGM and GEOID2022 reuse the model height result`() {
        val egm = pipeline.convert(src, ConversionRequest(HorizontalOutput.Legacy(TargetSystem.Geographic, GeodeticDatum.NAD83_2011),
            HeightOutput.Global(GeoidModelId.EGM2008)))
        val mh = egm.modelHeight as ModelHeight.Value
        assertEquals(HeightDetail(mh.ellipsoidalHeightM, GeodeticDatum.WGS84_ITRF2014.frame, mh.undulationM, GeoidModelId.EGM2008), egm.heightDetail)
        val g = pipeline.convert(src, ConversionRequest(HorizontalOutput.Legacy(TargetSystem.Geographic, GeodeticDatum.WGS84_ITRF2014),
            HeightOutput.Geoid2022, allowBeta = true))
        val gh = g.modelHeight as ModelHeight.Value
        assertEquals(HeightDetail(gh.ellipsoidalHeightM, ReferenceFrame.ITRF2020, gh.undulationM, GeoidModelId.GEOID2022), g.heightDetail)
    }

    @Test fun `missing ellipsoidal height leaves the detail empty, never zero`() {
        val noH = src.copy(ellipsoidalHeightM = null)
        for (v in listOf(VerticalReference.ELLIPSOIDAL, VerticalReference.GEOID18_ORTHOMETRIC)) {
            val d = pipeline.convert(noH, legacy(v)).heightDetail!!
            assertNull("$v", d.ellipsoidalHeightM); assertNull("$v", d.ellipsoidalFrame); assertNull("$v", d.undulationM)
        }
        val egm = pipeline.convert(noH, ConversionRequest(HorizontalOutput.Legacy(TargetSystem.Geographic, GeodeticDatum.WGS84_ITRF2014),
            HeightOutput.Global(GeoidModelId.EGM2008))).heightDetail!!
        assertNull(egm.ellipsoidalHeightM)
        assertEquals(GeoidModelId.EGM2008, egm.geoidModel)
    }
}

/** SourcePosition rejects invalid input instead of converting it into a plausible-looking result. */
class SourcePositionValidationTest {
    private fun src(lat: Double = 40.0, lon: Double = -77.0, h: Double? = 300.0, msl: Double? = null, epoch: Double = 2026.5) =
        SourcePosition(lat, lon, h, msl, GeodeticDatum.WGS84_ITRF2014, epoch)

    @Test fun `invalid coordinates, epochs and heights are caller errors`() {
        for (bad in listOf<() -> Any>(
            { src(lat = 90.000001) }, { src(lat = -91.0) }, { src(lat = Double.NaN) },
            { src(lon = 180.5) }, { src(lon = Double.NEGATIVE_INFINITY) },
            { src(epoch = Double.NaN) }, { src(h = Double.NaN) }, { src(h = Double.POSITIVE_INFINITY) }, { src(msl = Double.NaN) },
        )) assertEquals(IllegalArgumentException::class, runCatching(bad).exceptionOrNull()?.let { it::class })
    }

    @Test fun `edges, zero and negative heights and unknown heights are valid`() {
        src(lat = 90.0, lon = 180.0); src(lat = -90.0, lon = -180.0)
        src(h = 0.0); src(h = -33.1); src(h = null, msl = null)
    }
}
