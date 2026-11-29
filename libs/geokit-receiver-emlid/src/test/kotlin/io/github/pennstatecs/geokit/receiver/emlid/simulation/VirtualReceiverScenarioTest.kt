package io.github.pennstatecs.geokit.receiver.emlid.simulation

import io.github.pennstatecs.geokit.gnss.capture.AveragingPolicy
import io.github.pennstatecs.geokit.gnss.capture.EpochReference
import io.github.pennstatecs.geokit.gnss.capture.ObservationSession
import io.github.pennstatecs.geokit.gnss.capture.OccupationReferenceGate
import io.github.pennstatecs.geokit.gnss.model.RtkStatus
import io.github.pennstatecs.geokit.gnss.nmea.NmeaWriter
import io.github.pennstatecs.geokit.gnss.simulation.ReceiverEventKind
import io.github.pennstatecs.geokit.gnss.simulation.ReceiverScenario
import io.github.pennstatecs.geokit.gnss.simulation.ReceiverScenarioEvent
import io.github.pennstatecs.geokit.local.LocalEnu
import io.github.pennstatecs.geokit.receiver.emlid.EmlidReachModel
import io.github.pennstatecs.geokit.receiver.emlid.nmea.EtcNotification
import io.github.pennstatecs.geokit.receiver.emlid.nmea.EtcStateCode
import io.github.pennstatecs.geokit.receiver.emlid.tilt.CompensatedNmeaOutput
import io.github.pennstatecs.geokit.receiver.emlid.tilt.TiltMatch
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.util.Random
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sqrt

/**
 * End-to-end virtual receiver regression scenarios (Phase N): each replays a deterministic trace through the real
 * GeoKit chain (VirtualReceiverHarness) and states its expected fixes, timestamps, generations, provenance, accepted /
 * excluded observations, interruptions, reference interpretation and final averaging state. Synthetic evidence only:
 * nothing here establishes field accuracy.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class VirtualReceiverScenarioTest {
    private val origin = LocalEnu(41.0, -76.0, 150.0)

    // ----------------------------------------------------------------------------------------------- trace builder
    private class Trace {
        val events = ArrayList<ReceiverScenarioEvent>()
        fun connect(ms: Long, g: Long) = apply { events += ReceiverScenarioEvent(ms, g, ReceiverEventKind.CONNECT, null) }
        fun disconnect(ms: Long, g: Long) = apply { events += ReceiverScenarioEvent(ms, g, ReceiverEventKind.DISCONNECT, null) }
        fun line(ms: Long, g: Long, l: String) = apply { events += ReceiverScenarioEvent(ms, g, ReceiverEventKind.LINE, l) }
        fun build() = ReceiverScenario(events.sortedBy { it.elapsedMs })    // stable sort keeps same-time order
    }

    private fun utc(k: Double): Instant = VirtualReceiverHarness.DAY0.plusMillis(Math.round(k * 1000))
    private fun gga(k: Double, q: Int = 4, e: Double = 0.0, n: Double = 0.0, u: Double = 0.0, diffAge: Double? = 1.0): String {
        val p = origin.toGeodetic(e, n, u)
        return if (q == 0) NmeaWriter.gga(utc(k), null, null, 0, 0, null, null, null, null)
        else NmeaWriter.gga(utc(k), p.latDeg, p.lonDeg, q, 20, 0.7, p.heightM + 33.0, -33.0, diffAge)
    }
    private fun gst(k: Double, sigma: Double = 0.01) = NmeaWriter.gst(utc(k), 0.02, sigma * 1.2, sigma, 10.0, sigma, sigma, sigma * 2)
    private fun etc(k: Double, state: EtcStateCode = EtcStateCode.COMPENSATING, note: EtcNotification = EtcNotification.NONE) =
        EmlidEtcWriter.etc(utc(k), when (state) {
            EtcStateCode.OFF -> SyntheticEtc(EtcStateCode.OFF, EtcNotification.TILT_OFF, null, null, null, null, null, null)
            EtcStateCode.COMPENSATING -> SyntheticEtc(state, note, 123.4, 45.0, 12.0, 0.01, 0.01, 0.02)
            else -> SyntheticEtc(state, note, null, null, null, null, null, null)   // values only while compensating
        })

    /** One epoch k on generation g: GGA at k s (+0 ms), GST at +40 ms, optional ETC at +80 ms. */
    private fun Trace.epoch(k: Int, g: Long = 1, q: Int = 4, e: Double = 0.0, n: Double = 0.0, withGst: Boolean = true,
                            etc: String? = null, diffAge: Double? = 1.0, base: Long = 1_000) = apply {
        val t = base + k * 1000L
        line(t, g, gga(k.toDouble(), q, e, n, diffAge = diffAge))
        if (withGst) line(t + 40, g, gst(k.toDouble()))
        if (etc != null) line(t + 80, g, etc)
    }

    private fun harness(scope: TestScope, output: CompensatedNmeaOutput = CompensatedNmeaOutput.DISABLED, model: EmlidReachModel? = EmlidReachModel.RS4) =
        VirtualReceiverHarness(scope, model = model, output = output)

    private fun ObservationSession.samples(): Int = when (val s = state.value) {
        is ObservationSession.State.Capturing -> s.samples
        is ObservationSession.State.Complete -> s.result.samples
        else -> 0
    }

    private fun VirtualReceiverHarness.Occupation.noMixedReferences() =
        assertTrue("one position reference per occupation: ${gate.averagedByReference}", gate.averagedByReference.keys.size <= 1)

    // ------------------------------------------------------------------------------------------------ scenarios

    @Test fun `01 normal stationary RTK FIX - every epoch published once with its own arrival and averaged`() = runTest {
        val h = harness(this); val tr = Trace().connect(0, 1)
        for (k in 0 until 6) tr.epoch(k, etc = etc(k.toDouble(), EtcStateCode.OFF))
        val occ = h.startOccupation()
        h.play(tr.build()); h.advanceTo(10_000)
        assertEquals(6, h.published.size)
        h.published.forEachIndexed { k, f ->
            assertEquals(utc(k.toDouble()), f.timeUtc)
            assertEquals(1L, f.provenance!!.connectionGeneration)
            assertEquals("arrival = GGA line time (k s + 1 s), not release time", 1_000L + k * 1000, f.provenance!!.arrivalMonotonicMs)
        }
        assertEquals(6, occ.averaged.size); assertEquals(EpochReference.ANTENNA, occ.gate.bound); occ.noMixedReferences()
    }

    @Test fun `02 moving receiver - positions follow the trajectory, nothing is filtered for motion`() = runTest {
        val h = harness(this); val tr = Trace().connect(0, 1)
        for (k in 0 until 5) tr.epoch(k, e = 2.0 * k, n = 1.0 * k, withGst = false)
        h.play(tr.build()); h.advanceTo(8_000)
        assertEquals(5, h.published.size)
        h.published.forEachIndexed { k, f ->
            val enu = origin.toEnu(f.latDeg, f.lonDeg, f.altEllipsoidalM!!)
            assertEquals(2.0 * k, enu[0], 1e-3); assertEquals(1.0 * k, enu[1], 1e-3)
        }
    }

    @Test fun `03 FIX degrading to FLOAT - FLOAT epochs are published but never averaged under a FIX policy`() = runTest {
        val h = harness(this); val tr = Trace().connect(0, 1)
        for (k in 0 until 6) tr.epoch(k, q = if (k >= 3) 5 else 4, etc = etc(k.toDouble(), EtcStateCode.OFF))
        val occ = h.startOccupation(); h.play(tr.build()); h.advanceTo(9_000)
        assertEquals(6, h.published.size)
        assertEquals(3, occ.averaged.size); assertTrue(occ.averaged.all { it.rtkStatus == RtkStatus.FIX })
    }

    @Test fun `04 correction age beyond the policy - excluded`() = runTest {
        val h = harness(this); val tr = Trace().connect(0, 1)
        for (k in 0 until 4) tr.epoch(k, diffAge = if (k % 2 == 0) 1.0 else 30.0, etc = etc(k.toDouble(), EtcStateCode.OFF))
        val occ = h.startOccupation(); h.play(tr.build()); h.advanceTo(7_000)
        assertEquals(listOf(1.0, 1.0), occ.averaged.map { it.diffAgeS })
    }

    @Test fun `05 complete position loss and recovery - quality 0 publishes nothing, recovery resumes`() = runTest {
        val h = harness(this); val tr = Trace().connect(0, 1)
        for (k in 0 until 8) tr.epoch(k, q = if (k in 2..4) 0 else 4, withGst = false)
        h.play(tr.build()); h.advanceTo(11_000)
        assertEquals(listOf(0, 1, 5, 6, 7), h.published.map { (it.timeUtc.toEpochMilli() - utc(0.0).toEpochMilli()).toInt() / 1000 })
    }

    @Test fun `06 GST missing after GGA - released by the 300 ms hold, original arrival kept`() = runTest {
        val h = harness(this); val tr = Trace().connect(0, 1)
        tr.epoch(0); tr.epoch(1)                                      // GST cadence established
        tr.line(3_000, 1, gga(2.0))                                    // no GST for epoch 2
        h.play(tr.build()); h.advanceTo(3_500)
        val f = h.published.last()
        assertEquals(utc(2.0), f.timeUtc)
        assertEquals(3_000L, f.provenance!!.arrivalMonotonicMs)
        // Documented fuser rule: the latest GST is carried for at most one GST period while the RTK status is
        // unchanged (5 Hz GGA / 1 Hz GST support), so epoch 1's σ is reported for epoch 2.
        assertEquals(0.01, f.stdDevNorthM!!, 1e-6)
        // Beyond one period it is never carried.
        h.advanceTo(4_000); h.line(1, gga(4.0)); h.advanceTo(4_500)
        assertNull("GST older than one period is not attached", h.published.last().stdDevNorthM)
    }

    @Test fun `07 delayed GST - attached to its own epoch, arrival is the GGA's`() = runTest {
        val h = harness(this); val tr = Trace().connect(0, 1)
        tr.epoch(0); tr.epoch(1)
        tr.line(3_000, 1, gga(2.0)); tr.line(3_200, 1, gst(2.0, sigma = 0.05))
        h.play(tr.build()); h.advanceTo(3_300)
        val f = h.published.last()
        assertEquals(0.05, f.stdDevNorthM!!, 1e-6); assertEquals(3_000L, f.provenance!!.arrivalMonotonicMs)
    }

    @Test fun `08 duplicate GGA - one fix per epoch`() = runTest {
        val h = harness(this); val tr = Trace().connect(0, 1)
        tr.line(1_000, 1, gga(0.0)); tr.line(1_010, 1, gga(0.0)); tr.line(2_000, 1, gga(1.0))
        h.play(tr.build()); h.advanceTo(3_000)
        assertEquals(2, h.published.size)
    }

    @Test fun `09 out-of-order observations - each averaged at most once, a stale one not at all`() = runTest {
        val h = harness(this); val tr = Trace().connect(0, 1)
        for ((ms, k) in listOf(1_000L to 10.0, 2_000L to 12.0, 3_000L to 11.0, 4_000L to 13.0, 5_000L to 6.0)) {
            tr.line(ms, 1, gga(k)); tr.line(ms + 80, 1, etc(k, EtcStateCode.OFF))
        }
        val occ = h.startOccupation(); h.play(tr.build()); h.advanceTo(6_000)
        assertEquals(5, h.published.size)
        // 11 s arrives 1 s late (within the 3 s freshness): a genuine epoch, averaged once. 6 s arrives 7 s late: excluded.
        assertEquals(listOf(10.0, 12.0, 11.0, 13.0).map { utc(it) }, occ.averaged.map { it.timeUtc })
    }

    @Test fun `10 corrupted checksums - rejected by the strict registry, counted, never published`() = runTest {
        val h = harness(this); val tr = Trace().connect(0, 1)
        val good = gga(0.0)
        val bad = good.substringBefore('*') + "*" + (if (good.endsWith("00")) "01" else "00")
        tr.line(1_000, 1, bad); tr.line(2_000, 1, gga(1.0))
        h.play(tr.build()); h.advanceTo(3_000)
        assertEquals(1, h.unparseableLines); assertEquals(listOf(utc(1.0)), h.published.map { it.timeUtc })
    }

    @Test fun `11 receiver clock moving backward - fixes published, the stale epochs not averaged`() = runTest {
        val h = harness(this); val tr = Trace().connect(0, 1)
        for (k in 0 until 3) { tr.line(1_000L + k * 1000, 1, gga(k.toDouble())); tr.line(1_080L + k * 1000, 1, etc(k.toDouble(), EtcStateCode.OFF)) }
        for (k in 0 until 2) { tr.line(4_000L + k * 1000, 1, gga(-3600.0 + k)); tr.line(4_080L + k * 1000, 1, etc(-3600.0 + k, EtcStateCode.OFF)) }
        val occ = h.startOccupation(); h.play(tr.build()); h.advanceTo(7_000)
        assertEquals(5, h.published.size)
        assertEquals(3, occ.averaged.size)
    }

    @Test fun `12 UTC midnight crossing - epochs stay ordered when the date advances`() = runTest {
        val h = harness(this); val tr = Trace().connect(0, 1)
        val before = Instant.parse("2026-11-28T23:59:59Z"); val after = Instant.parse("2026-11-29T00:00:00Z")
        val p = origin.toGeodetic(0.0, 0.0, 0.0)
        tr.line(1_000, 1, NmeaWriter.rmc(before, p.latDeg, p.lonDeg, true, 0.0, 0.0))
        tr.line(1_010, 1, NmeaWriter.gga(before, p.latDeg, p.lonDeg, 4, 20, 0.7, 183.0, -33.0, 1.0))
        tr.line(2_000, 1, NmeaWriter.rmc(after, p.latDeg, p.lonDeg, true, 0.0, 0.0))
        tr.line(2_010, 1, NmeaWriter.gga(after, p.latDeg, p.lonDeg, 4, 20, 0.7, 183.0, -33.0, 1.0))
        h.play(tr.build()); h.advanceTo(3_000)
        assertEquals(listOf(before, after), h.published.map { it.timeUtc })
    }

    @Test fun `13 connection loss during a pending GST hold - the held GGA is flushed at end of stream with its own arrival`() = runTest {
        val h = harness(this); val tr = Trace().connect(0, 1)
        tr.epoch(0); tr.epoch(1); tr.line(3_000, 1, gga(2.0)); tr.disconnect(3_100, 1)
        h.play(tr.build())
        assertEquals(utc(2.0), h.published.last().timeUtc)
        assertEquals(3_000L, h.published.last().provenance!!.arrivalMonotonicMs)
        assertEquals(1L, h.published.last().provenance!!.connectionGeneration)
    }

    @Test fun `14 reconnect with an obsolete delayed GGA - dropped, never published under the new connection`() = runTest {
        val h = harness(this)
        val tr = Trace().connect(0, 1).line(1_000, 1, gga(0.0)).disconnect(1_500, 1).connect(2_000, 2)
            .line(2_100, 1, gga(1.0)).line(3_000, 2, gga(2.0))
        h.play(tr.build()); h.advanceTo(4_000)
        assertEquals(1, h.staleLinesDropped)
        assertEquals(listOf(1L to utc(0.0), 2L to utc(2.0)), h.published.map { it.provenance!!.connectionGeneration!! to it.timeUtc })
    }

    @Test fun `15 reconnect with an obsolete delayed ETC - never pairs with the new connection's fix`() = runTest {
        val h = harness(this, CompensatedNmeaOutput.ENABLED)
        val tr = Trace().connect(0, 1).line(1_000, 1, etc(0.5)).connect(2_000, 2).line(2_050, 1, etc(1.0)).line(2_100, 2, gga(1.0))
        h.play(tr.build()); h.advanceTo(3_000)
        val fix = h.published.single()
        assertEquals(TiltMatch.NO_ETC_SEEN, h.associator.associateNow(fix).match)
    }

    @Test fun `16 reconnect with identical UTC epoch times - evidence of one connection never matches another`() = runTest {
        val h = harness(this, CompensatedNmeaOutput.ENABLED)
        val tr = Trace().connect(0, 1).line(1_000, 1, gga(5.0)).line(1_080, 1, etc(5.0)).connect(2_000, 2).line(2_000, 2, gga(5.0))
        h.play(tr.build()); h.advanceTo(3_000)
        val (old, new) = h.published
        assertFalse(h.associator.isCurrent(old))
        assertEquals(TiltMatch.NO_ETC_SEEN, h.associator.associateNow(new).match)
    }

    /** Tilt engine lifecycle with compensated output enabled: only compensating epochs may become the pole tip. */
    private fun tiltRun(scope: TestScope, states: List<Pair<EtcStateCode, EtcNotification>>, policy: AveragingPolicy? = null): Pair<VirtualReceiverHarness, VirtualReceiverHarness.Occupation> {
        val h = harness(scope, CompensatedNmeaOutput.ENABLED); val tr = Trace().connect(0, 1)
        // Warm-up ETC (as a live RS4 stream): without any ETC yet, the first epoch has no tilt evidence and is
        // (correctly) never averaged as the pole tip.
        tr.line(500, 1, etc(-0.5, states.first().first, states.first().second))
        states.forEachIndexed { k, (s, n) -> tr.epoch(k, etc = etc(k.toDouble(), s, n)) }
        val occ = if (policy == null) h.startOccupation() else h.startOccupation(policy)
        h.play(tr.build()); h.advanceTo(1_000L + states.size * 1000L + 1_000)
        return h to occ
    }

    @Test fun `17 tilt initialisation - setup and alignment epochs are never averaged as the pole tip`() = runTest {
        val (_, occ) = tiltRun(this, listOf(EtcStateCode.SETUP to EtcNotification.NONE, EtcStateCode.ALIGNMENT to EtcNotification.NONE,
            EtcStateCode.COMPENSATING to EtcNotification.NONE, EtcStateCode.COMPENSATING to EtcNotification.NONE))
        occ.noMixedReferences()
        assertTrue(occ.averaged.all { f -> occ.classified.first { it.first === f }.second == EpochReference.POLE_TIP })
        assertEquals(2, occ.averaged.size)
    }

    @Test fun `18 successful tilt compensation - pole tip bound and averaged`() = runTest {
        val (_, occ) = tiltRun(this, List(5) { EtcStateCode.COMPENSATING to EtcNotification.NONE })
        assertEquals(EpochReference.POLE_TIP, occ.gate.bound); assertEquals(5, occ.averaged.size)
    }

    @Test fun `19-20 tilt alignment loss stops the occupation, and a later recovery does not restart it`() = runTest {
        val states = List(3) { EtcStateCode.COMPENSATING to EtcNotification.NONE } + List(14) { EtcStateCode.ALIGNMENT to EtcNotification.NONE } +
            List(3) { EtcStateCode.COMPENSATING to EtcNotification.NONE }
        val (_, occ) = tiltRun(this, states)
        assertEquals(3, occ.averaged.size)
        assertTrue("stopped: ${occ.gate.stoppedBy}", occ.gate.stoppedBy != null)
        occ.noMixedReferences()
    }

    @Test fun `21-23 receiver warnings - fast motion, bad GNSS and filter fault epochs are not averaged`() = runTest {
        for (note in listOf(EtcNotification.FAST_MOTION, EtcNotification.BAD_GNSS, EtcNotification.FILTER_FAULT)) {
            val (_, occ) = tiltRun(this, listOf(EtcStateCode.COMPENSATING to EtcNotification.NONE, EtcStateCode.COMPENSATING to note,
                EtcStateCode.COMPENSATING to note, EtcStateCode.COMPENSATING to EtcNotification.NONE))
            assertEquals("$note", 2, occ.averaged.size)
            assertTrue(occ.averaged.none { it.timeUtc == utc(1.0) || it.timeUtc == utc(2.0) })
        }
    }

    @Test fun `24 antenna to pole-tip output change during an occupation - stopped, never mixed`() = runTest {
        val h = harness(this, CompensatedNmeaOutput.DISABLED); val tr = Trace().connect(0, 1)
        for (k in 0 until 3) tr.epoch(k, etc = etc(k.toDouble()))
        val occ = h.startOccupation(); h.play(tr.build())
        assertEquals(EpochReference.ANTENNA, occ.gate.bound)
        h.settingsChanged(output = CompensatedNmeaOutput.ENABLED)            // user enables compensated output
        val tr2 = Trace(); for (k in 3 until 6) tr2.epoch(k, etc = etc(k.toDouble()))
        h.play(tr2.build()); h.advanceTo(8_000)
        assertEquals(3, occ.averaged.size)
        assertEquals(OccupationReferenceGate.StopReason.REFERENCE_CHANGED, occ.gate.stoppedBy?.reason)
        occ.noMixedReferences()
    }

    @Test fun `25 profile change during a suspended association - the waiting epoch is not averaged`() = runTest {
        val h = harness(this, CompensatedNmeaOutput.ENABLED); val tr = Trace().connect(0, 1)
        tr.line(500, 1, etc(-0.5)); tr.epoch(0, etc = etc(0.0))
        tr.line(2_000, 1, gga(1.0)); tr.line(2_040, 1, gst(1.0))          // its ETC has not arrived: association waits
        val occ = h.startOccupation(); h.play(tr.build())
        h.settingsChanged(model = EmlidReachModel.RS4_PRO)                  // profile changed while waiting
        h.line(1, etc(1.0)); h.advanceTo(3_000)
        assertEquals(listOf(utc(0.0)), occ.averaged.map { it.timeUtc })
    }

    @Test fun `26 endpoint change during an occupation - no fix of the old connection is admitted after the change`() = runTest {
        val h = harness(this); val tr = Trace().connect(0, 1)
        for (k in 0 until 3) tr.epoch(k, etc = etc(k.toDouble(), EtcStateCode.OFF))
        tr.connect(4_500, 2)                                                 // new endpoint = new connection
        tr.line(4_600, 1, gga(4.0))                                           // late line of the old connection
        for (k in 4 until 6) tr.epoch(k, g = 2, etc = etc(k.toDouble(), EtcStateCode.OFF), base = 1_200)
        val occ = h.startOccupation(); h.play(tr.build()); h.advanceTo(8_000)
        assertEquals(1, h.staleLinesDropped)
        val after = occ.averaged.filter { it.provenance!!.arrivalMonotonicMs!! > 4_500 }
        assertTrue(after.all { it.provenance!!.connectionGeneration == 2L })
    }

    private fun meanEnu(fixes: List<io.github.pennstatecs.geokit.gnss.model.Fix>): DoubleArray {
        val v = fixes.map { origin.toEnu(it.latDeg, it.lonDeg, it.altEllipsoidalM!!) }
        return DoubleArray(3) { k -> v.sumOf { it[k] } / v.size }
    }

    private fun ObservationSession.resultEnu(): DoubleArray {
        val r = (state.value as ObservationSession.State.Complete).result
        return origin.toEnu(r.latDeg, r.lonDeg, r.altEllipsoidalM!!)
    }

    @Test fun `27 correlated noise during averaging - the result is the mean of exactly the admitted epochs`() = runTest {
        val h = harness(this); val tr = Trace().connect(0, 1)
        val rnd = Random(20261129L); var e = 0.0; var n = 0.0; val a = 0.9
        for (k in 0 until 30) {
            e = a * e + sqrt(1 - a * a) * 0.02 * rnd.nextGaussian(); n = a * n + sqrt(1 - a * a) * 0.02 * rnd.nextGaussian()
            tr.epoch(k, e = e, n = n, etc = etc(k.toDouble(), EtcStateCode.OFF))
        }
        val occ = h.startOccupation(AveragingPolicy(minDurationSec = 0, maxDurationSec = 600, minSamples = 30, requiredMinStatus = RtkStatus.FIX))
        h.play(tr.build()); h.advanceTo(33_000)
        assertEquals(30, occ.averaged.size)
        val want = meanEnu(occ.averaged); val got = occ.session.resultEnu()
        assertEquals(want[0], got[0], 1e-6); assertEquals(want[1], got[1], 1e-6)
    }

    @Test fun `28-29 persistent drift and a sudden jump are averaged, not corrected - spread shows them`() = runTest {
        val h = harness(this); val tr = Trace().connect(0, 1)
        for (k in 0 until 20) tr.epoch(k, e = 0.001 * k + (if (k >= 10) 0.30 else 0.0), etc = etc(k.toDouble(), EtcStateCode.OFF))
        val occ = h.startOccupation(AveragingPolicy(minDurationSec = 0, maxDurationSec = 600, minSamples = 20, requiredMinStatus = RtkStatus.FIX))
        h.play(tr.build()); h.advanceTo(23_000)
        val got = occ.session.resultEnu()
        assertEquals(0.0095 + 0.15, got[0], 1e-4)    // mean of the drifted + stepped positions (GGA quantises ~0.2 mm)
        val r = (occ.session.state.value as ObservationSession.State.Complete).result
        assertTrue("spread reveals the jump: ${r.spreadHorizontalM}", (r.spreadHorizontalM ?: 0.0) > 0.1)
    }

    @Test fun `30 reported accuracy understating the actual noise - visible in the measured spread`() = runTest {
        val h = harness(this); val tr = Trace().connect(0, 1); val rnd = Random(7)
        for (k in 0 until 30) tr.epoch(k, e = 0.05 * rnd.nextGaussian(), n = 0.05 * rnd.nextGaussian(), etc = etc(k.toDouble(), EtcStateCode.OFF))
        val occ = h.startOccupation(AveragingPolicy(minDurationSec = 0, maxDurationSec = 600, minSamples = 30, requiredMinStatus = RtkStatus.FIX))
        h.play(tr.build()); h.advanceTo(33_000)
        val reported = h.published.last().stdDevNorthM!!               // after the GST cadence is established
        val r = (occ.session.state.value as ObservationSession.State.Complete).result
        assertEquals(0.01, reported, 1e-6)
        assertTrue("spread ${r.spreadHorizontalM} ≫ reported σ $reported", r.spreadHorizontalM!! > 3 * reported)
    }

    @Test fun `31 compensated output followed by uncompensated - reference change stops, no mixing`() = runTest {
        val (_, occ) = tiltRun(this, List(3) { EtcStateCode.COMPENSATING to EtcNotification.NONE } + List(3) { EtcStateCode.OFF to EtcNotification.TILT_OFF })
        assertEquals(3, occ.averaged.size)
        assertEquals(OccupationReferenceGate.StopReason.REFERENCE_CHANGED, occ.gate.stoppedBy?.reason)
        occ.noMixedReferences()
    }

    @Test fun `32 reconnect after the occupation completed - late epochs never change the result`() = runTest {
        val h = harness(this); val tr = Trace().connect(0, 1)
        for (k in 0 until 3) tr.epoch(k, etc = etc(k.toDouble(), EtcStateCode.OFF))
        val occ = h.startOccupation(AveragingPolicy(minDurationSec = 0, maxDurationSec = 600, minSamples = 3, requiredMinStatus = RtkStatus.FIX))
        h.play(tr.build()); h.advanceTo(5_000)
        val done = occ.session.state.value as ObservationSession.State.Complete
        val tr2 = Trace().connect(5_500, 2); for (k in 5 until 8) tr2.epoch(k, g = 2, e = 5.0, etc = etc(k.toDouble(), EtcStateCode.OFF))
        h.play(tr2.build()); h.advanceTo(10_000)
        assertEquals(done, occ.session.state.value); assertEquals(3, occ.averaged.size)
    }

    @Test fun `33 disconnect immediately before completion - the flushed final epoch completes the occupation`() = runTest {
        val h = harness(this); val tr = Trace().connect(0, 1)
        for (k in 0 until 3) tr.epoch(k, etc = etc(k.toDouble(), EtcStateCode.OFF))
        tr.line(4_000, 1, gga(3.0)); tr.line(4_080, 1, etc(3.0, EtcStateCode.OFF)); tr.disconnect(4_100, 1)
        val occ = h.startOccupation(AveragingPolicy(minDurationSec = 0, maxDurationSec = 600, minSamples = 4, requiredMinStatus = RtkStatus.FIX))
        h.play(tr.build()); h.advanceTo(6_000)
        assertTrue(occ.session.state.value is ObservationSession.State.Complete)
        assertEquals(4, occ.averaged.size); assertTrue(occ.averaged.all { it.provenance!!.connectionGeneration == 1L })
    }

    /** THE provenance regression: received before a profile reset, released after it by its GST. */
    @Test fun `34 profile change while a GGA is held for its GST - the held epoch is not averaged`() = runTest {
        val h = harness(this, CompensatedNmeaOutput.DISABLED); val tr = Trace().connect(0, 1)
        for (k in 0 until 2) tr.epoch(k, etc = etc(k.toDouble(), EtcStateCode.OFF))
        tr.line(3_000, 1, gga(2.0))                                            // held: GST expected
        val occ = h.startOccupation(); h.play(tr.build())
        h.advanceTo(3_100); h.settingsChanged(model = EmlidReachModel.RS4_PRO)  // reset while held
        h.advanceTo(3_150); h.line(1, gst(2.0)); h.line(1, etc(2.0, EtcStateCode.OFF)); h.advanceTo(4_000)
        val held = h.published.last()
        assertEquals(utc(2.0), held.timeUtc); assertEquals(3_000L, held.provenance!!.arrivalMonotonicMs)
        assertFalse("received before the reset: not current", h.associator.isCurrent(held))
        assertTrue(occ.averaged.none { it === held }); assertEquals(2, occ.averaged.size)
    }

    @Test fun `35 obsolete admission after a replacement connection starts - refused, the average is untouched`() = runTest {
        val h = harness(this); val tr = Trace().connect(0, 1)
        tr.epoch(0, etc = etc(0.0, EtcStateCode.OFF))
        h.play(tr.build()); h.advanceTo(1_500)
        val fix = h.published.single()
        val rev = h.associator.evidenceRevision
        h.connect(2)                                                           // replacement before the commit
        var averaged = false
        assertFalse(h.associator.runIfCurrent(fix, rev) { averaged = true; true })
        assertFalse(averaged)
    }

    @Test fun `scenario traces round-trip through the codec and replay identically`() = runTest {
        val tr = Trace().connect(0, 1); for (k in 0 until 4) tr.epoch(k, etc = etc(k.toDouble(), EtcStateCode.OFF))
        val scenario = tr.build()
        val decoded = io.github.pennstatecs.geokit.gnss.simulation.ReceiverScenarioCodec.decode(
            io.github.pennstatecs.geokit.gnss.simulation.ReceiverScenarioCodec.encode(scenario))
        val a = harness(this); a.play(scenario); a.advanceTo(6_000)
        val b = harness(this); b.play(decoded); b.advanceTo(12_000)
        assertEquals(a.published.map { it.timeUtc to it.latDeg }, b.published.map { it.timeUtc to it.latDeg })
        assertTrue(abs(hypot(1.0, 0.0) - 1.0) < 1e-15)
    }
}
