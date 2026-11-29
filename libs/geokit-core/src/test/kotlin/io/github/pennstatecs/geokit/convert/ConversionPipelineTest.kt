package io.github.pennstatecs.geokit.convert

import io.github.pennstatecs.geokit.crs.CrsLookup
import io.github.pennstatecs.geokit.crs.CrsRegistry
import io.github.pennstatecs.geokit.datum.FrameTransformationRegistry
import io.github.pennstatecs.geokit.datum.ReferenceFrame
import io.github.pennstatecs.geokit.geoid.Geoid18Grid
import io.github.pennstatecs.geokit.geoid.Geoid2022Model
import io.github.pennstatecs.geokit.geoid.Geoid2022TimeDependent
import io.github.pennstatecs.geokit.geoid.GeoidModelId
import io.github.pennstatecs.geokit.geoid.GeoidModelInfo
import io.github.pennstatecs.geokit.geoid.GeoidResult
import io.github.pennstatecs.geokit.geoid.GeoidUnavailableReason
import io.github.pennstatecs.geokit.geoid.GlobalGeoidModels
import io.github.pennstatecs.geokit.geoid.TimeDependentGeoid
import org.junit.Assert.*
import org.junit.Test

class ConversionPipelineTest {
    private val source = SourcePosition(41.3477, -76.0226, 390.0, 424.0, GeodeticDatum.WGS84_ITRF2014, 2026.886)
    private val frames = FrameTransformationRegistry.NSRS2022_BETA
    private val geoid = GeoidLookup.of(Geoid18Grid.fromClasspath())
    private val egm96 = GlobalGeoidModels.egm96()
    private val egm2008 = GlobalGeoidModels.egm2008()
    private val g2022 = Geoid2022TimeDependent(Geoid2022Model.bundled())
    private val pipeline = ConversionPipeline(geoid, betaFrames = frames, globalModel = {
        when (it) {
            GeoidModelId.EGM96 -> egm96
            GeoidModelId.EGM2008 -> egm2008
            else -> null
        }
    }, geoid2022 = { g2022 })

    @Test fun `legacy systems and units match the original engine exactly`() {
        val old = CoordinateConverter(geoid)
        for (target in listOf(TargetSystem.Geographic, TargetSystem.UtmAuto, TargetSystem.StatePlane(6562))) {
            for (datum in GeodeticDatum.entries) for (unit in LengthUnit.entries) for (vertical in VerticalReference.entries) {
                val request = ConversionRequest(HorizontalOutput.Legacy(target, datum), HeightOutput.Legacy(vertical), unit)
                val got = pipeline.convert(source, request)
                val expected = old.convert(source, OutputSystem(target, datum, unit, vertical))
                assertEquals(expected.northing, got.northing)
                assertEquals(expected.outsideZone, got.outsideZone)
                assertEquals(expected.zoneLabel, got.zoneLabel)
                assertEquals(expected.verticalDatumName, got.verticalDatumName)
                assertEquals(expected.latDeg, got.latDeg, 0.0)
                assertEquals(expected.lonDeg, got.lonDeg, 0.0)
                assertEquals(expected.heightM, got.heightM)
                assertEquals(expected.height, got.height)
                assertEquals(expected.easting, got.easting)
                assertEquals(expected.heightUnavailableReason, got.heightUnavailableReason)
            }
        }
    }

    @Test fun `global and beta height choices compose with legacy and beta output`() {
        val zone = (CrsRegistry(frameRegistry = frames).byId("spcs2022:421001") as CrsLookup.Found).definition
        val beta = HorizontalOutput.Beta(BetaTarget.StatePlane(zone))
        val legacy = HorizontalOutput.Legacy(TargetSystem.UtmAuto, GeodeticDatum.ITRF2020)
        for (horizontal in listOf(beta, legacy)) {
            for (height in listOf(HeightOutput.Global(GeoidModelId.EGM96), HeightOutput.Global(GeoidModelId.EGM2008), HeightOutput.Geoid2022)) {
                val out = pipeline.convert(source, ConversionRequest(horizontal, height, LengthUnit.US_SURVEY_FOOT, allowBeta = true))
                val modelHeight = out.modelHeight as ModelHeight.Value
                assertEquals(when (height) {
                    is HeightOutput.Global -> if (height.model == GeoidModelId.EGM96) egm96.info else egm2008.info
                    else -> g2022.info
                }, modelHeight.info)
                assertEquals(modelHeight.heightM, out.heightM!!, 0.0)
                assertEquals(out.heightM!! / out.unit.metresPerUnit, out.height!!, 0.0)
                assertEquals(source.epochYear, out.epochYear, 0.0)
                assertEquals(if (horizontal == beta) LengthUnit.INTERNATIONAL_FOOT else LengthUnit.US_SURVEY_FOOT, out.unit)
            }
        }
    }

    @Test fun `missing heights and models remain unavailable and beta is opt in`() {
        val legacy = HorizontalOutput.Legacy(TargetSystem.Geographic, GeodeticDatum.WGS84_ITRF2014)
        val request = ConversionRequest(legacy, HeightOutput.Global(GeoidModelId.EGM96))
        val missing = pipeline.convert(source.copy(ellipsoidalHeightM = null), request)
        assertNull(missing.height)
        assertSame(ModelHeight.MissingEllipsoidalHeight, missing.modelHeight)
        val noModels = ConversionPipeline(GeoidLookup.NONE)
        assertSame(ModelHeight.MissingModel, noModels.convert(source, request).modelHeight)
        val geo2022 = ConversionRequest(legacy, HeightOutput.Geoid2022)
        assertTrue(runCatching { pipeline.convert(source, geo2022) }.exceptionOrNull() is IllegalArgumentException)
        val beta = ConversionRequest(HorizontalOutput.Beta(BetaTarget.Geographic(ReferenceFrame.NATRF2022)),
            HeightOutput.Legacy(VerticalReference.RECEIVER_MSL))
        assertTrue(runCatching { pipeline.convert(source, beta) }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(runCatching { noModels.convert(source, beta.copy(allowBeta = true)) }.exceptionOrNull() is IllegalStateException)
    }

    @Test fun `missing model coverage is not substituted and GEOID18 absence is distinct`() {
        val horizontal = HorizontalOutput.Legacy(TargetSystem.Geographic, GeodeticDatum.WGS84_ITRF2014)
        val requested = mutableListOf<GeoidModelId>()
        val limited = ConversionPipeline(GeoidLookup.NONE, globalModel = { id ->
            requested += id
            if (id == GeoidModelId.EGM2008) egm2008 else egm96
        })
        val norway = source.copy(latDeg = 60.5, lonDeg = 4.5)
        val out = limited.convert(norway, ConversionRequest(horizontal, HeightOutput.Global(GeoidModelId.EGM2008)))
        assertNull(out.heightM)
        val missing = out.modelHeight as ModelHeight.GeoidUnavailable
        assertEquals(GeoidUnavailableReason.TILE_NOT_AVAILABLE, missing.result.reason)
        assertEquals(egm2008.info, missing.info)
        assertEquals(listOf(GeoidModelId.EGM2008), requested)
        val noGrid = limited.convert(source, ConversionRequest(horizontal, HeightOutput.Legacy(VerticalReference.GEOID18_ORTHOMETRIC)))
        assertNull(noGrid.heightM)
        assertEquals(HeightUnavailableReason.OUTSIDE_GEOID18_COVERAGE, noGrid.heightUnavailableReason)
        val noReceiver = limited.convert(source.copy(receiverMslHeightM = null),
            ConversionRequest(horizontal, HeightOutput.Legacy(VerticalReference.RECEIVER_MSL)))
        assertNull(noReceiver.heightM)
        assertEquals(HeightUnavailableReason.NO_RECEIVER_MSL, noReceiver.heightUnavailableReason)
    }

    @Test fun `typed GEOID2022 preserves unavailable provenance without fallback`() {
        val unavailable = object : TimeDependentGeoid {
            override val info: GeoidModelInfo = g2022.info
            override fun undulationAt(latDeg: Double, lonDeg: Double, epochYear: Double): GeoidResult =
                GeoidResult.Unavailable(GeoidUnavailableReason.DATA_LOADING, GeoidModelId.GEOID2022, "loading")
        }
        val request = ConversionRequest(HorizontalOutput.Legacy(TargetSystem.Geographic, GeodeticDatum.WGS84_ITRF2014),
            HeightOutput.Geoid2022, allowBeta = true)
        val p = ConversionPipeline(geoid, betaFrames = frames, geoid2022 = { unavailable })
        val result = p.convert(source, request).modelHeight as ModelHeight.GeoidUnavailable
        assertEquals(unavailable.info, result.info)
        assertEquals(GeoidUnavailableReason.DATA_LOADING, result.result.reason)
        val missing = ConversionPipeline(geoid, betaFrames = frames, geoid2022 = { null })
        assertSame(ModelHeight.MissingModel, missing.convert(source, request).modelHeight)
        val noHeight = ConversionPipeline(geoid, betaFrames = frames, geoid2022 = { error("must not load") })
        assertSame(ModelHeight.MissingEllipsoidalHeight,
            noHeight.convert(source.copy(ellipsoidalHeightM = null), request).modelHeight)
    }

    @Test fun `unknown SPCS zone and invalid UTM latitude fail instead of substituting`() {
        assertTrue(runCatching { TargetSystem.StatePlane(99999) }.exceptionOrNull() is IllegalArgumentException)
        val request = ConversionRequest(HorizontalOutput.Legacy(TargetSystem.UtmAuto, GeodeticDatum.WGS84_ITRF2014),
            HeightOutput.Legacy(VerticalReference.ELLIPSOIDAL))
        assertTrue(runCatching { pipeline.convert(source.copy(latDeg = 91.0), request) }.exceptionOrNull() is IllegalArgumentException)
    }

    @Test fun `beta output retains legacy height metadata and missing-height reasons`() {
        val horizontal = HorizontalOutput.Beta(BetaTarget.Geographic(ReferenceFrame.NATRF2022))
        val legacy = CoordinateConverter(geoid)
        for (vertical in VerticalReference.entries) {
            for (s in listOf(source, source.copy(ellipsoidalHeightM = null, receiverMslHeightM = null))) {
                val request = ConversionRequest(horizontal, HeightOutput.Legacy(vertical), allowBeta = true)
                val out = pipeline.convert(s, request)
                val base = legacy.convert(s, OutputSystem(vertical = vertical))
                assertEquals(base.heightUnavailableReason, out.heightUnavailableReason)
                if (vertical == VerticalReference.ELLIPSOIDAL) {
                    assertEquals(out.beta!!.ellipsoidalHeightM, out.heightM)
                } else {
                    assertEquals(base.heightM, out.heightM)
                    assertEquals(base.verticalDatumName, out.verticalDatumName)
                }
            }
        }
    }
}
