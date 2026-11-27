package io.github.pennstatecs.geokit.convert

import io.github.pennstatecs.geokit.crs.CrsLookup
import io.github.pennstatecs.geokit.crs.CrsRegistry
import io.github.pennstatecs.geokit.datum.CoordinateEpoch
import io.github.pennstatecs.geokit.datum.FrameTransformationLookup
import io.github.pennstatecs.geokit.datum.FrameTransformationRegistry
import io.github.pennstatecs.geokit.datum.Itrf2014ToNad83
import io.github.pennstatecs.geokit.datum.ReferenceFrame
import io.github.pennstatecs.geokit.ellipsoid.GeodeticPosition
import io.github.pennstatecs.geokit.geoid.Geoid18Grid
import io.github.pennstatecs.geokit.geoid.Geoid2022Model
import io.github.pennstatecs.geokit.geoid.Geoid2022TimeDependent
import io.github.pennstatecs.geokit.geoid.GeoidModelId
import io.github.pennstatecs.geokit.geoid.GeoidResult
import io.github.pennstatecs.geokit.geoid.GeoidUnavailableReason
import io.github.pennstatecs.geokit.geoid.GlobalGeoidModels
import io.github.pennstatecs.geokit.geoid.TimeDependentGeoid
import io.github.pennstatecs.geokit.projection.Utm
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Library-level coverage of the whole conversion pipeline (the categories of the consolidation brief):
 * every expectation is derived from the underlying GeoKit primitives, so a result is pinned exactly
 * (delta 0.0) wherever the pipeline only composes them.
 */
class ConversionPipelineCoverageTest {
    private val epoch = 2026.886
    private val wgs = SourcePosition(41.3477, -76.0226, 390.0, 424.0, GeodeticDatum.WGS84_ITRF2014, epoch)
    private val nad = wgs.copy(datum = GeodeticDatum.NAD83_2011)
    private val grid = Geoid18Grid.fromClasspath()
    private val geoid18 = GeoidLookup.of(grid)
    private val beta = FrameTransformationRegistry.NSRS2022_BETA
    private val egm96 = GlobalGeoidModels.egm96()
    private val egm2008 = GlobalGeoidModels.egm2008()
    private val g2022 = Geoid2022TimeDependent(Geoid2022Model.bundled())
    private val pipeline = ConversionPipeline(geoid18, betaFrames = beta, globalModel = {
        when (it) {
            GeoidModelId.EGM96 -> egm96
            GeoidModelId.EGM2008 -> egm2008
            else -> null
        }
    }, geoid2022 = { g2022 })
    private val zone421001 = (CrsRegistry(frameRegistry = beta).byId("spcs2022:421001") as CrsLookup.Found).definition

    private fun legacy(system: TargetSystem, datum: GeodeticDatum, height: HeightOutput = HeightOutput.Legacy(VerticalReference.ELLIPSOIDAL),
        unit: LengthUnit = LengthUnit.METRE, allowBeta: Boolean = false) =
        ConversionRequest(HorizontalOutput.Legacy(system, datum), height, unit, allowBeta)

    private fun at(from: ReferenceFrame, to: ReferenceFrame, p: GeodeticPosition, registry: FrameTransformationRegistry = beta) =
        (registry.find(from, to, CoordinateEpoch(epoch)) as FrameTransformationLookup.Available).apply(p)

    private val wgsPosition = GeodeticPosition(wgs.latDeg, wgs.lonDeg, wgs.ellipsoidalHeightM!!)

    // --- Geographic, UTM, SPCS83 ---------------------------------------------------------------------

    @Test fun `geographic output in the source datum is the source unchanged`() {
        for (datum in GeodeticDatum.entries) {
            val s = wgs.copy(datum = datum)
            val out = pipeline.convert(s, legacy(TargetSystem.Geographic, datum))
            assertEquals(s.latDeg, out.latDeg, 0.0)
            assertEquals(s.lonDeg, out.lonDeg, 0.0)
            assertEquals(s.ellipsoidalHeightM!!, out.heightM!!, 0.0)
            assertNull(out.eastingM)
            assertNull(out.northingM)
            assertEquals(datum.frame, out.frame)
        }
    }

    @Test fun `UTM output is Utm forward of the output datum position`() {
        val n = Itrf2014ToNad83.forward(wgsPosition, epoch)
        val out = pipeline.convert(wgs, legacy(TargetSystem.UtmAuto, GeodeticDatum.NAD83_2011))
        val u = Utm.forward(n.latDeg, n.lonDeg)
        assertEquals(u.eastingM, out.eastingM!!, 0.0)
        assertEquals(u.northingM, out.northingM!!, 0.0)
        assertEquals("UTM 18N", out.legacy!!.zoneLabel)
    }

    @Test fun `SPCS83 is always NAD83 2011 whatever datum is requested`() {
        val n = Itrf2014ToNad83.forward(wgsPosition, epoch)
        val zone = TargetSystem.StatePlane(6562)
        val (e, north) = zone.zone.projection.forward(n.latDeg, n.lonDeg)
        for (datum in GeodeticDatum.entries) {
            val out = pipeline.convert(wgs, legacy(zone, datum))
            assertEquals(e, out.eastingM!!, 0.0)
            assertEquals(north, out.northingM!!, 0.0)
            assertEquals(ReferenceFrame.NAD83_2011, out.frame)
            assertEquals("SPCS 3701", out.legacy!!.zoneLabel)
            assertFalse(out.outsideZone)
        }
        val far = pipeline.convert(wgs.copy(latDeg = 34.05, lonDeg = -118.24), legacy(zone, GeodeticDatum.NAD83_2011))
        assertTrue("a Los Angeles point is outside PA North", far.outsideZone)
    }

    // --- SPCS2022 (beta) -----------------------------------------------------------------------------

    @Test fun `SPCS2022 projects the zone frame position at the source epoch`() {
        val frame = checkNotNull(zone421001.frame)
        val p = at(ReferenceFrame.WGS84_AS_ITRF2014, frame, wgsPosition)
        val (e, n) = zone421001.forward(p.latDeg, p.lonDeg)
        val out = pipeline.convert(wgs, ConversionRequest(HorizontalOutput.Beta(BetaTarget.StatePlane(zone421001)),
            HeightOutput.Legacy(VerticalReference.ELLIPSOIDAL), allowBeta = true))
        assertEquals(e, out.eastingM!!, 0.0)
        assertEquals(n, out.northingM!!, 0.0)
        assertEquals(p.latDeg, out.latDeg, 0.0)
        assertEquals(p.heightM, out.heightM!!, 0.0)
        assertEquals(frame, out.frame)
        assertEquals(epoch, out.beta!!.epochYear, 0.0)
        assertTrue(out.beta!!.transformationDatasets.isNotEmpty())
        assertFalse(out.outsideZone)
    }

    // --- Units ---------------------------------------------------------------------------------------

    @Test fun `unit conversions divide the metre values exactly`() {
        for (unit in LengthUnit.entries) {
            val out = pipeline.convert(wgs, legacy(TargetSystem.StatePlane(6562), GeodeticDatum.NAD83_2011, unit = unit))
            assertEquals(unit, out.unit)
            assertEquals(out.eastingM!! / unit.metresPerUnit, out.easting!!, 0.0)
            assertEquals(out.northingM!! / unit.metresPerUnit, out.northing!!, 0.0)
            assertEquals(out.heightM!! / unit.metresPerUnit, out.height!!, 0.0)
            assertEquals(out.heightM!!, unit.toMetres(unit.fromMetres(out.heightM!!)), 1e-9)
        }
    }

    @Test fun `only SPCS2022 replaces US survey feet with international feet`() {
        val stateplane = HorizontalOutput.Beta(BetaTarget.StatePlane(zone421001))
        val geographic = HorizontalOutput.Beta(BetaTarget.Geographic(ReferenceFrame.NATRF2022))
        val h = HeightOutput.Legacy(VerticalReference.ELLIPSOIDAL)
        for (unit in LengthUnit.entries) {
            val sp = pipeline.convert(wgs, ConversionRequest(stateplane, h, unit, allowBeta = true))
            assertEquals(if (unit == LengthUnit.US_SURVEY_FOOT) LengthUnit.INTERNATIONAL_FOOT else unit, sp.unit)
            assertEquals(unit, pipeline.convert(wgs, ConversionRequest(geographic, h, unit, allowBeta = true)).unit)
            assertEquals(unit, pipeline.convert(wgs, legacy(TargetSystem.StatePlane(6562), GeodeticDatum.NAD83_2011, unit = unit)).unit)
        }
    }

    // --- Frame transformations and epochs ------------------------------------------------------------

    @Test fun `supported datum steps are the registered transformations at the source epoch`() {
        val toNad = pipeline.convert(wgs, legacy(TargetSystem.Geographic, GeodeticDatum.NAD83_2011))
        val n = Itrf2014ToNad83.forward(wgsPosition, epoch)
        assertEquals(n.latDeg, toNad.latDeg, 0.0)
        assertEquals(n.lonDeg, toNad.lonDeg, 0.0)
        assertEquals(n.heightM, toNad.heightM!!, 0.0)
        val toItrf2020 = pipeline.convert(nad, legacy(TargetSystem.Geographic, GeodeticDatum.ITRF2020))
        val i = at(ReferenceFrame.NAD83_2011, ReferenceFrame.ITRF2020,
            GeodeticPosition(nad.latDeg, nad.lonDeg, nad.ellipsoidalHeightM!!), FrameTransformationRegistry.DEFAULT)
        assertEquals(i.latDeg, toItrf2020.latDeg, 0.0)
        assertEquals(i.lonDeg, toItrf2020.lonDeg, 0.0)
        assertEquals(i.heightM, toItrf2020.heightM!!, 0.0)
    }

    @Test fun `the coordinate epoch is carried and drives time-dependent steps`() {
        val request = legacy(TargetSystem.Geographic, GeodeticDatum.NAD83_2011)
        val a = pipeline.convert(wgs.copy(epochYear = 2010.0), request)
        val b = pipeline.convert(wgs.copy(epochYear = 2030.0), request)
        assertEquals(2010.0, a.epochYear, 0.0)
        assertEquals(2030.0, b.epochYear, 0.0)
        assertNotEquals(a.latDeg, b.latDeg, 0.0)
        val betaOut = pipeline.convert(wgs.copy(epochYear = 2024.25), ConversionRequest(
            HorizontalOutput.Beta(BetaTarget.Geographic(ReferenceFrame.NATRF2022)), HeightOutput.Geoid2022, allowBeta = true))
        assertEquals(2024.25, betaOut.epochYear, 0.0)
        assertEquals(2024.25, betaOut.beta!!.epochYear, 0.0)
    }

    @Test fun `transformTo is the converter datum step and reuses positions already in the target`() {
        val p = GeodeticPosition(nad.latDeg, nad.lonDeg, 390.0)
        val e = CoordinateEpoch(epoch)
        val w = GeodeticDatum.NAD83_2011.transformTo(GeodeticDatum.WGS84_ITRF2014, p, e)
        val expected = Itrf2014ToNad83.inverse(p, epoch)
        assertEquals(expected.latDeg, w.latDeg, 0.0)
        assertEquals(expected.lonDeg, w.lonDeg, 0.0)
        assertEquals(expected.heightM, w.heightM, 0.0)
        for (d in GeodeticDatum.entries) assertSame(p, d.transformTo(d, p, e))
        val viaConverter = CoordinateConverter(GeoidLookup.NONE).convert(nad, OutputSystem(datum = GeodeticDatum.WGS84_ITRF2014))
        assertEquals(expected.latDeg, viaConverter.latDeg, 0.0)
        assertTrue(runCatching {
            GeodeticDatum.NAD83_2011.transformTo(GeodeticDatum.ITRF2020, p, e, FrameTransformationRegistry(emptyList()))
        }.exceptionOrNull() is IllegalStateException)
    }

    // --- Heights: ellipsoidal, orthometric, models ---------------------------------------------------

    @Test fun `ellipsoidal zero is a real height and orthometric heights subtract the model once`() {
        val zero = pipeline.convert(wgs.copy(ellipsoidalHeightM = 0.0), legacy(TargetSystem.Geographic, GeodeticDatum.WGS84_ITRF2014))
        assertEquals(0.0, zero.heightM!!, 0.0)
        assertNull(zero.heightUnavailableReason)
        val n = Itrf2014ToNad83.forward(wgsPosition, epoch)
        val geoid18Out = pipeline.convert(wgs, legacy(TargetSystem.Geographic, GeodeticDatum.WGS84_ITRF2014,
            HeightOutput.Legacy(VerticalReference.GEOID18_ORTHOMETRIC)))
        assertEquals(n.heightM - grid.undulation(n.latDeg, n.lonDeg)!!, geoid18Out.heightM!!, 0.0)
        assertEquals("NAVD88", geoid18Out.legacy!!.verticalDatumName)
        val receiver = pipeline.convert(wgs, legacy(TargetSystem.Geographic, GeodeticDatum.NAD83_2011,
            HeightOutput.Legacy(VerticalReference.RECEIVER_MSL)))
        assertEquals(424.0, receiver.heightM!!, 0.0)
        for (model in listOf(egm96, egm2008)) {
            val out = pipeline.convert(nad, legacy(TargetSystem.Geographic, GeodeticDatum.NAD83_2011, HeightOutput.Global(model.info.id)))
            val w = at(ReferenceFrame.NAD83_2011, ReferenceFrame.WGS84_AS_ITRF2014,
                GeodeticPosition(nad.latDeg, nad.lonDeg, nad.ellipsoidalHeightM!!), FrameTransformationRegistry.DEFAULT)
            val un = (model.undulation(w.latDeg, w.lonDeg) as GeoidResult.Value).undulationM
            assertEquals(w.heightM - un, out.heightM!!, 0.0)
            assertEquals(model.info, (out.modelHeight as ModelHeight.Value).info)
        }
        val g = pipeline.convert(wgs, legacy(TargetSystem.Geographic, GeodeticDatum.WGS84_ITRF2014, HeightOutput.Geoid2022, allowBeta = true))
        val p = at(ReferenceFrame.WGS84_AS_ITRF2014, ReferenceFrame.ITRF2020, wgsPosition)
        val un = (g2022.undulationAt(p.latDeg, p.lonDeg, epoch) as GeoidResult.Value).undulationM
        assertEquals(p.heightM - un, g.heightM!!, 0.0)
        assertEquals(g2022.info, (g.modelHeight as ModelHeight.Value).info)
    }

    @Test fun `a raw GEOID2022 lookup wrapped with TimeDependentGeoid of gives the same height`() {
        val wrapped = TimeDependentGeoid.of(g2022.info) { lat, lon, e -> g2022.undulationAt(lat, lon, e) }
        val viaWrapper = ConversionPipeline(geoid18, betaFrames = beta, geoid2022 = { wrapped })
        val request = legacy(TargetSystem.Geographic, GeodeticDatum.WGS84_ITRF2014, HeightOutput.Geoid2022, allowBeta = true)
        assertEquals(pipeline.convert(wgs, request), viaWrapper.convert(wgs, request))
        val raw = ModelHeightConverter(beta).geoid2022(wgs, true) { g2022::undulationAt } as ModelHeight.Value
        assertEquals(raw.copy(info = g2022.info), viaWrapper.convert(wgs, request).modelHeight)
    }

    @Test fun `missing ellipsoidal height leaves every height unavailable but keeps the horizontal position`() {
        val noH = wgs.copy(ellipsoidalHeightM = null)
        for (v in listOf(VerticalReference.ELLIPSOIDAL, VerticalReference.GEOID18_ORTHOMETRIC)) {
            val out = pipeline.convert(noH, legacy(TargetSystem.UtmAuto, GeodeticDatum.NAD83_2011, HeightOutput.Legacy(v)))
            assertNull(out.heightM)
            assertNotNull(out.eastingM)
            assertEquals(HeightUnavailableReason.NO_ELLIPSOIDAL_HEIGHT, out.heightUnavailableReason)
        }
        for (h in listOf(HeightOutput.Global(GeoidModelId.EGM96), HeightOutput.Global(GeoidModelId.EGM2008), HeightOutput.Geoid2022)) {
            val out = pipeline.convert(noH, legacy(TargetSystem.Geographic, GeodeticDatum.WGS84_ITRF2014, h, allowBeta = true))
            assertNull(out.heightM)
            assertSame(ModelHeight.MissingEllipsoidalHeight, out.modelHeight)
            assertNull(out.heightUnavailableReason)
        }
        val b = pipeline.convert(noH, ConversionRequest(HorizontalOutput.Beta(BetaTarget.StatePlane(zone421001)),
            HeightOutput.Legacy(VerticalReference.ELLIPSOIDAL), allowBeta = true))
        assertNull(b.heightM)
        assertNull(b.beta!!.ellipsoidalHeightM)
        assertNotNull(b.eastingM)
    }

    @Test fun `geoid data outside coverage is reported, never substituted`() {
        val europe = wgs.copy(latDeg = 48.85, lonDeg = 2.35)
        val g18 = pipeline.convert(europe, legacy(TargetSystem.Geographic, GeodeticDatum.WGS84_ITRF2014,
            HeightOutput.Legacy(VerticalReference.GEOID18_ORTHOMETRIC)))
        assertNull(g18.heightM)
        assertEquals(HeightUnavailableReason.OUTSIDE_GEOID18_COVERAGE, g18.heightUnavailableReason)
        val e2008 = pipeline.convert(europe, legacy(TargetSystem.Geographic, GeodeticDatum.WGS84_ITRF2014,
            HeightOutput.Global(GeoidModelId.EGM2008))).modelHeight as ModelHeight.GeoidUnavailable
        assertEquals(GeoidModelId.EGM2008, e2008.result.model)
        val g2022Out = pipeline.convert(europe, legacy(TargetSystem.Geographic, GeodeticDatum.WGS84_ITRF2014,
            HeightOutput.Geoid2022, allowBeta = true))
        assertNull(g2022Out.heightM)
        val unavailable = g2022Out.modelHeight as ModelHeight.GeoidUnavailable
        assertEquals(GeoidModelId.GEOID2022, unavailable.result.model)
        assertTrue(unavailable.result.reason == GeoidUnavailableReason.TILE_NOT_AVAILABLE ||
            unavailable.result.reason == GeoidUnavailableReason.OUTSIDE_COVERAGE)
        // EGM96 is worldwide: available where EGM2008 is not bundled, but only when asked for.
        assertTrue(pipeline.convert(europe, legacy(TargetSystem.Geographic, GeodeticDatum.WGS84_ITRF2014,
            HeightOutput.Global(GeoidModelId.EGM96))).modelHeight is ModelHeight.Value)
    }

    // --- Unsupported systems, beta restrictions, boundaries and failures -----------------------------

    @Test fun `unsupported systems and models are rejected`() {
        assertTrue(runCatching { HeightOutput.Global(GeoidModelId.GEOID18) }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(runCatching { HeightOutput.Global(GeoidModelId.GEOID2022) }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(runCatching { TargetSystem.StatePlane(4326) }.exceptionOrNull() is IllegalArgumentException)
        val notBeta = ConversionRequest(HorizontalOutput.Beta(BetaTarget.Geographic(ReferenceFrame.ITRF2020)),
            HeightOutput.Legacy(VerticalReference.ELLIPSOIDAL), allowBeta = true)
        assertTrue(runCatching { pipeline.convert(wgs, notBeta) }.exceptionOrNull() is IllegalArgumentException)
        val spcs83 = (CrsRegistry.DEFAULT.byId("EPSG:6562") as CrsLookup.Found).definition
        val spcs83AsBeta = ConversionRequest(HorizontalOutput.Beta(BetaTarget.StatePlane(spcs83)),
            HeightOutput.Legacy(VerticalReference.ELLIPSOIDAL), allowBeta = true)
        assertTrue(runCatching { pipeline.convert(wgs, spcs83AsBeta) }.exceptionOrNull() is IllegalArgumentException)
    }

    @Test fun `beta products need explicit opt-in and a registry with beta edges`() {
        val horizontal = HorizontalOutput.Beta(BetaTarget.StatePlane(zone421001))
        val ell = HeightOutput.Legacy(VerticalReference.ELLIPSOIDAL)
        assertTrue(runCatching { pipeline.convert(wgs, ConversionRequest(horizontal, ell)) }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(runCatching {
            pipeline.convert(wgs, legacy(TargetSystem.Geographic, GeodeticDatum.WGS84_ITRF2014, HeightOutput.Geoid2022))
        }.exceptionOrNull() is IllegalArgumentException)
        val defaultOnly = ConversionPipeline(geoid18, geoid2022 = { g2022 })
        assertTrue(runCatching {
            defaultOnly.convert(wgs, ConversionRequest(horizontal, ell, allowBeta = true))
        }.exceptionOrNull() is IllegalStateException)
        // GEOID2022 needs only ITRF2020, which DEFAULT has: the beta height works without beta frames.
        assertTrue(defaultOnly.convert(wgs, legacy(TargetSystem.Geographic, GeodeticDatum.WGS84_ITRF2014,
            HeightOutput.Geoid2022, allowBeta = true)).modelHeight is ModelHeight.Value)
        // Legacy requests never need the opt-in.
        assertNotNull(defaultOnly.convert(wgs, legacy(TargetSystem.UtmAuto, GeodeticDatum.ITRF2020)).eastingM)
    }

    @Test fun `UTM zone boundaries, hemispheres and the antimeridian`() {
        fun utm(lat: Double, lon: Double) = pipeline.convert(wgs.copy(latDeg = lat, lonDeg = lon),
            legacy(TargetSystem.UtmAuto, GeodeticDatum.WGS84_ITRF2014)).legacy!!
        assertEquals(18, utm(41.0, -78.0).utmZone)
        assertEquals(17, utm(41.0, -78.000001).utmZone)
        val south = utm(-33.9, 151.2)
        assertEquals(56, south.utmZone)
        assertEquals('S', south.utmHemisphere)
        assertEquals(60, utm(10.0, 180.0).utmZone)
        assertEquals(1, utm(10.0, -180.0).utmZone)
        assertTrue(runCatching { utm(91.0, 0.0) }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(runCatching { utm(0.0, 180.5) }.exceptionOrNull() is IllegalArgumentException)
    }

    @Test fun `a registry without a datum path fails instead of substituting`() {
        val disconnected = ConversionPipeline(geoid18, frames = FrameTransformationRegistry(emptyList()))
        assertTrue(runCatching {
            disconnected.convert(wgs, legacy(TargetSystem.Geographic, GeodeticDatum.NAD83_2011))
        }.exceptionOrNull() is IllegalStateException)
        assertTrue(runCatching {
            disconnected.convert(wgs, legacy(TargetSystem.Geographic, GeodeticDatum.WGS84_ITRF2014, HeightOutput.Global(GeoidModelId.EGM96)))
        }.isSuccess)   // no model supplied: MissingModel, no datum step attempted
        val noGeoid2022Frame = ConversionPipeline(geoid18, betaFrames = FrameTransformationRegistry(emptyList()), geoid2022 = { g2022 })
        assertTrue(noGeoid2022Frame.convert(nad, legacy(TargetSystem.Geographic, GeodeticDatum.NAD83_2011,
            HeightOutput.Geoid2022, allowBeta = true)).modelHeight is ModelHeight.FrameUnavailable)
    }
}
