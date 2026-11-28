package consumer

import io.github.pennstatecs.geokit.ar.model.ModelBounds
import io.github.pennstatecs.geokit.ar.model.ModelCorrectionMatrix
import io.github.pennstatecs.geokit.ar.model.ModelPlacementOrigin
import io.github.pennstatecs.geokit.ar.model.ModelTransform
import io.github.pennstatecs.geokit.ar.model.Vec3
import io.github.pennstatecs.geokit.convert.ConversionPipeline
import io.github.pennstatecs.geokit.convert.ConversionRequest
import io.github.pennstatecs.geokit.convert.GeodeticDatum
import io.github.pennstatecs.geokit.convert.GeoidLookup
import io.github.pennstatecs.geokit.convert.HeightOutput
import io.github.pennstatecs.geokit.convert.HorizontalOutput
import io.github.pennstatecs.geokit.convert.LengthUnit
import io.github.pennstatecs.geokit.convert.ModelHeight
import io.github.pennstatecs.geokit.convert.SourcePosition
import io.github.pennstatecs.geokit.convert.TargetSystem
import io.github.pennstatecs.geokit.convert.VerticalReference
import io.github.pennstatecs.geokit.convert.transformTo
import io.github.pennstatecs.geokit.datum.CoordinateEpoch
import io.github.pennstatecs.geokit.ellipsoid.GeodeticPosition
import io.github.pennstatecs.geokit.geoid.Geoid18Grid
import io.github.pennstatecs.geokit.geoid.GeoidModelId
import io.github.pennstatecs.geokit.geoid.GlobalGeoidModels
import io.github.pennstatecs.geokit.gnss.accuracy.AccuracyEstimator
import io.github.pennstatecs.geokit.gnss.accuracy.CorrectionAgeMonitor
import io.github.pennstatecs.geokit.gnss.accuracy.CorrectionAgeState
import io.github.pennstatecs.geokit.gnss.accuracy.UereTable
import io.github.pennstatecs.geokit.gnss.accuracy.VerticalAccuracyStatus
import io.github.pennstatecs.geokit.gnss.accuracy.VerticalAccuracyValidity
import io.github.pennstatecs.geokit.gnss.bus.adapters.NmeaFuser
import io.github.pennstatecs.geokit.gnss.capture.AveragingPolicy
import io.github.pennstatecs.geokit.gnss.capture.EpochReference
import io.github.pennstatecs.geokit.gnss.capture.ObservationSession
import io.github.pennstatecs.geokit.gnss.capture.OccupationReferenceGate
import io.github.pennstatecs.geokit.gnss.model.Fix
import io.github.pennstatecs.geokit.gnss.model.Provider
import io.github.pennstatecs.geokit.gnss.model.RtkStatus
import io.github.pennstatecs.geokit.gnss.nmea.parse.DefaultNmeaRegistry
import io.github.pennstatecs.geokit.gnss.nmea.parse.NmeaFrameStatus
import io.github.pennstatecs.geokit.gnss.nmea.parse.NmeaFraming
import io.github.pennstatecs.geokit.gnss.nmea.sentence.GGA
import io.github.pennstatecs.geokit.models.georef.GlbGeoreferenceDetector
import io.github.pennstatecs.geokit.models.gltf.GltfFactsReader
import io.github.pennstatecs.geokit.receiver.emlid.EmlidReachModel
import io.github.pennstatecs.geokit.receiver.emlid.nmea.ETC
import io.github.pennstatecs.geokit.receiver.emlid.nmea.EmlidNmea
import io.github.pennstatecs.geokit.receiver.emlid.nmea.EtcFields
import io.github.pennstatecs.geokit.receiver.emlid.tilt.CompensatedNmeaOutput
import io.github.pennstatecs.geokit.receiver.emlid.tilt.EmlidEpochReference
import io.github.pennstatecs.geokit.receiver.emlid.tilt.EmlidPositionReference
import io.github.pennstatecs.geokit.receiver.emlid.tilt.EmlidTiltTracker
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * GeoKit used the way an outside JVM project would: published artifacts only, no SurReal AR, no Android SDK.
 * One test per documented capability; each is also a usage example.
 */
class GeoKitConsumerTest {

    private val source = SourcePosition(40.7934, -77.86, 350.0, null, GeodeticDatum.WGS84_ITRF2014, 2026.886)
    private val egm2008 = GlobalGeoidModels.egm2008()
    private val pipeline = ConversionPipeline(
        geoid18 = GeoidLookup.of(Geoid18Grid.fromClasspath()),
        globalModel = { id -> if (id == GeoidModelId.EGM2008) egm2008 else null },
    )

    /** 1. Geographic, UTM and State Plane (SPCS83) conversions. */
    @Test fun `geographic, UTM and State Plane`() {
        val geo = pipeline.convert(source, ConversionRequest(
            HorizontalOutput.Legacy(TargetSystem.Geographic, GeodeticDatum.NAD83_2011), HeightOutput.Legacy(VerticalReference.ELLIPSOIDAL)))
        assertNull(geo.eastingM)
        val utm = pipeline.convert(source, ConversionRequest(
            HorizontalOutput.Legacy(TargetSystem.UtmAuto, GeodeticDatum.WGS84_ITRF2014), HeightOutput.Legacy(VerticalReference.ELLIPSOIDAL)))
        assertEquals("UTM 18N", utm.zoneLabel)
        val spcs = pipeline.convert(source, ConversionRequest(
            HorizontalOutput.Legacy(TargetSystem.StatePlane(6562), GeodeticDatum.NAD83_2011),
            HeightOutput.Legacy(VerticalReference.ELLIPSOIDAL), LengthUnit.US_SURVEY_FOOT))
        assertNotNull(spcs.easting); assertNotNull(spcs.northing)
        assertEquals(LengthUnit.US_SURVEY_FOOT, spcs.unit)
    }

    /** 2. Datum transformation at a coordinate epoch (time-dependent ITRF2014 ⇄ NAD83(2011)). */
    @Test fun `datum transformation with coordinate epochs`() {
        val p = GeodeticPosition(40.7934, -77.86, 350.0)
        val a = GeodeticDatum.WGS84_ITRF2014.transformTo(GeodeticDatum.NAD83_2011, p, CoordinateEpoch(2010.0))
        val b = GeodeticDatum.WGS84_ITRF2014.transformTo(GeodeticDatum.NAD83_2011, p, CoordinateEpoch(2026.886))
        assertTrue("about 1 m between the frames", kotlin.math.abs(a.heightM - p.heightM) in 0.1..3.0)
        assertTrue("the epoch matters", a.latDeg != b.latDeg)
    }

    /** 3. Geoid-based heights: GEOID18 (NAVD88) and EGM2008, H = h − N, one subtraction. */
    @Test fun `geoid-based elevations`() {
        val navd88 = pipeline.convert(source, ConversionRequest(
            HorizontalOutput.Legacy(TargetSystem.Geographic, GeodeticDatum.NAD83_2011), HeightOutput.Legacy(VerticalReference.GEOID18_ORTHOMETRIC)))
        assertEquals("NAVD88", navd88.verticalDatumName)
        assertNotNull(navd88.heightM)
        // The h (NAD83(2011)) and N behind the height, from the same calculation — no intermediate object needed.
        val d = navd88.heightDetail!!
        assertEquals(GeoidModelId.GEOID18, d.geoidModel)
        assertEquals(navd88.heightM!!, d.ellipsoidalHeightM!! - d.undulationM!!, 0.0)
        val egm = pipeline.convert(source, ConversionRequest(
            HorizontalOutput.Legacy(TargetSystem.Geographic, GeodeticDatum.WGS84_ITRF2014), HeightOutput.Global(GeoidModelId.EGM2008)))
        val h = egm.modelHeight as ModelHeight.Value
        assertEquals(h.ellipsoidalHeightM - h.undulationM, egm.heightM!!, 0.0)
    }

    private fun recordedFixes(fixture: String): List<Fix> {
        val fixes = mutableListOf<Fix>()
        val fuser = NmeaFuser(Provider.EXTERNAL_TCP, DefaultNmeaRegistry.create(verifyChecksum = true, requireChecksum = true),
            onFix = { fixes += it }, onGsv = {})
        javaClass.getResourceAsStream("/nmea/$fixture")!!.bufferedReader().forEachLine { fuser.accept(it.trimEnd('\r')) }
        fuser.flush()
        return fixes
    }

    /** 4. NMEA framing, parsing and recorded-stream replay (Reach RS4 capture). */
    @Test fun `NMEA parsing and recorded stream replay`() {
        assertEquals(NmeaFrameStatus.MALFORMED, NmeaFraming.check("not nmea"))
        val fixes = recordedFixes("reach_nmea_capture.txt")
        assertTrue(fixes.size > 100)
        assertTrue(fixes.any { it.rtkStatus == RtkStatus.FIX })
    }

    /** 5. GNSS observation averaging (ECEF mean) over the recorded RTK Fixed epochs. */
    @Test fun `GNSS observation averaging`() = runBlocking {
        val fixes = recordedFixes("reach_nmea_capture.txt")
        val session = ObservationSession(this, fixes.asFlow(), AveragingPolicy(
            minDurationSec = 0, maxDurationSec = 60, minSamples = 10, requiredMinStatus = RtkStatus.FIX,
            maxFixAgeSec = 3600, maxDiffAgeSec = 30))
        session.start()
        val done = withTimeout(20_000) { session.state.first { it is ObservationSession.State.Complete } }
        val r = (done as ObservationSession.State.Complete).result
        assertTrue(r.samples >= 10)
        assertNotNull(r.hAccM)
        session.cancel()
    }

    /** 6. Receiver-independent quality: reported vs estimated accuracy, invalid heights, correction age. */
    @Test fun `receiver-independent quality assessment`() {
        val fix = recordedFixes("reach_nmea_capture.txt").first { it.rtkStatus == RtkStatus.FIX }
        val estimate = AccuracyEstimator.estimate1SigmaMeters(fix.copy(hAccM = null, vAccM = null), UereTable())
        assertNotNull("DOP x UERE estimate", estimate.horizontalMeters)
        assertEquals(VerticalAccuracyStatus.INVALID, VerticalAccuracyValidity.classify(999.0, null))
        val monitor = CorrectionAgeMonitor(agingS = 10.0, staleS = 15.0, marginS = 2.0, holdMs = 3_000)
        assertEquals(CorrectionAgeState.STALE, monitor.update(true, 20.0, RtkStatus.FIX, 0))
        assertEquals("recovery is held", CorrectionAgeState.STALE, monitor.update(true, 1.0, RtkStatus.FIX, 1_000))
    }

    /** 7. Emlid position reference + occupation integrity on the recorded RS4 capture (ETC). */
    @Test fun `Emlid position reference interpretation`() {
        val registry = DefaultNmeaRegistry.create(verifyChecksum = true, requireChecksum = true, extraParsers = EmlidNmea.parsers)
        val tracker = EmlidTiltTracker()
        val gate = OccupationReferenceGate(noValidEpochsMs = 10_000)
        var lastGga: Pair<GGA, Long>? = null
        var clock = 0L
        val references = mutableListOf<EpochReference>()
        fun settle() {
            val (g, at) = lastGga ?: return
            lastGga = null
            val tilt = tracker.associate(g, at)
            val r = EmlidPositionReference.classify(EmlidReachModel.RS4, CompensatedNmeaOutput.ENABLED, "34.10", tilt)
            val ref = EmlidEpochReference.of(r)
            references += ref
            gate.decide(EmlidEpochReference.evidence(ref, r, tilt), averaged = 0, nowMs = at)
        }
        javaClass.getResourceAsStream("/nmea/reach_nmea_withimu.txt")!!.bufferedReader().forEachLine { raw ->
            val s = registry.parse(raw.trimEnd('\r')) ?: return@forEachLine
            val tag = when (s) { is GGA -> s.timeRaw; is ETC -> s.timeRaw; else -> null }
            EtcFields.parseTimeOfDay(tag)?.let { clock = maxOf(clock, Math.round(it * 1000)) }
            when (s) { is GGA -> { settle(); lastGga = s to clock }; is ETC -> tracker.onEtc(s, clock + 1); else -> Unit }
        }
        settle()
        assertTrue(references.count { it == EpochReference.POLE_TIP } > references.size / 2)
        assertEquals(EpochReference.POLE_TIP, gate.bound)
    }

    /** 8. Model file inspection and georeferencing (GLB). */
    @Test fun `model inspection and georeferencing`() {
        val file = File.createTempFile("tri", ".glb").also { it.deleteOnExit(); it.writeBytes(georeferencedGlb()) }
        val facts = GltfFactsReader.read(file)
        assertNull(facts.parseError)
        assertEquals(1L, facts.triangleCount)
        val r = GlbGeoreferenceDetector.detect(file)
        assertEquals(41.0, (r as GlbGeoreferenceDetector.Result.Found).origin.latitudeDeg, 1e-6)
    }

    /** 9 + 10. AR placement maths: forward placement (renderer composition) and its inverse. */
    @Test fun `AR placement forward and inverse`() {
        val bounds = ModelBounds(Vec3(-2f, 0f, -1f), Vec3(2f, 3f, 1f))
        val offsets = bounds.resolveOffsets(ModelPlacementOrigin.BOTTOM_CENTER, Vec3(0f, 0f, 0f), 0.25f)
        val eff = ModelTransform.normalizationScale(2f) * 1.5f
        val cm = ModelCorrectionMatrix.base(eff, offsets.anchorPoint.x, offsets.anchorPoint.y, offsets.anchorPoint.z)
        val m = ModelTransform.compose(cm, 30f, 0f, 0f, offsets.nudge.x, offsets.nudge.y, offsets.nudge.z)
        val corner = Vec3(2f, 3f, 1f)
        val w = ModelCorrectionMatrix.transformPoint(m, corner.x, corner.y, corner.z)
        val back = ModelTransform.toLocal(Vec3(w[0], w[1], w[2]), offsets.anchorPoint, offsets.nudge, 30f, 0f, 0f, eff)
        assertEquals(corner.x, back.x, 1e-4f); assertEquals(corner.y, back.y, 1e-4f); assertEquals(corner.z, back.z, 1e-4f)
        val ext = ModelTransform.verticalExtent(bounds, offsets.anchorPoint, eff.toDouble(), 0.0, 0.0)
        assertEquals("bottom-centre placement sits on the anchor", 0.0, ext.bottomM, 1e-6)
    }

    /** A georeferenced triangle near 41 N 76 W (Metashape Y-up: X = lon, Y = height, Z = −lat). */
    private fun georeferencedGlb(): ByteArray {
        val bin = ByteBuffer.allocate(36).order(ByteOrder.LITTLE_ENDIAN)
        floatArrayOf(-76.002f, 298f, -41.002f, -75.998f, 302f, -40.998f, -76.000f, 300f, -41.000f).forEach { bin.putFloat(it) }
        var json = ("""{"asset":{"version":"2.0"},"scenes":[{"nodes":[0]}],"nodes":[{"mesh":0}],""" +
            """"meshes":[{"primitives":[{"attributes":{"POSITION":0}}]}],""" +
            """"accessors":[{"componentType":5126,"type":"VEC3","count":3,"bufferView":0,""" +
            """"min":[-76.002,298,-41.002],"max":[-75.998,302,-40.998]}],""" +
            """"bufferViews":[{"buffer":0,"byteLength":36}],"buffers":[{"byteLength":36}]}""").toByteArray()
        while (json.size % 4 != 0) json += ' '.code.toByte()
        val total = 12 + 8 + json.size + 8 + 36
        return ByteBuffer.allocate(total).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(0x46546C67); putInt(2); putInt(total)
            putInt(json.size); putInt(0x4E4F534A); put(json)
            putInt(36); putInt(0x004E4942); put(bin.array())
        }.array()
    }
}
