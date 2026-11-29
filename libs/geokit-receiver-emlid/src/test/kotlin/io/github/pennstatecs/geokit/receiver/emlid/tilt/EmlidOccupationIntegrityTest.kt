package io.github.pennstatecs.geokit.receiver.emlid.tilt

import io.github.pennstatecs.geokit.gnss.capture.EpochReference
import io.github.pennstatecs.geokit.gnss.capture.OccupationReferenceGate
import io.github.pennstatecs.geokit.gnss.capture.OccupationReferenceGate.Decision
import io.github.pennstatecs.geokit.gnss.nmea.parse.DefaultNmeaRegistry
import io.github.pennstatecs.geokit.gnss.nmea.sentence.GGA
import io.github.pennstatecs.geokit.receiver.emlid.EmlidReachModel
import io.github.pennstatecs.geokit.receiver.emlid.nmea.ETC
import io.github.pennstatecs.geokit.receiver.emlid.nmea.EmlidNmea
import io.github.pennstatecs.geokit.receiver.emlid.nmea.EtcFields
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Standalone occupation integrity on the recorded RS4 capture (`reach_nmea_withimu.txt`, every ETC ACTIVE): registry →
 * [EmlidTiltTracker] → [EmlidPositionReference] → [EmlidEpochReference] → geokit-gnss [OccupationReferenceGate], with
 * no SurReal AR types. Receive times are simulated from the time tags (ms), +1 ms per line within an epoch.
 */
class EmlidOccupationIntegrityTest {

    private data class Epoch(val reference: EpochReference, val decision: Decision)

    private fun occupy(
        output: CompensatedNmeaOutput, firmware: String?, model: EmlidReachModel? = EmlidReachModel.RS4,
        resource: String = "/nmea/reach_nmea_withimu.txt",
    ): List<Epoch> {
        val lines = javaClass.getResourceAsStream(resource)!!.bufferedReader().readLines()
        val registry = DefaultNmeaRegistry.create(verifyChecksum = true, requireChecksum = true, extraParsers = EmlidNmea.parsers)
        val tracker = EmlidTiltTracker()
        val gate = OccupationReferenceGate(noValidEpochsMs = 10_000, referenceLossMs = 3_000)
        val out = mutableListOf<Epoch>()
        var pending: Pair<GGA, Long>? = null
        var clockMs = 0L
        var lineInEpoch = 0
        var averaged = 0
        fun settle() {
            val (g, at) = pending ?: return
            pending = null
            val tilt = tracker.associate(g, at)
            val result = EmlidPositionReference.classify(model, output, firmware, tilt,
                tiltOnBeforeEpoch = tracker.latestReading()?.state?.let { it != EmlidTiltState.OFF } == true)
            val ref = EmlidEpochReference.of(result)
            val d = gate.decide(EmlidEpochReference.evidence(ref, result, tilt), averaged, at)
            if (d == Decision.Accept) { averaged++; gate.commit(EmlidEpochReference.evidence(ref, result, tilt)) }
            out += Epoch(ref, d)
        }
        lines.map { it.trimEnd('\r') }.filter { it.startsWith("$") }.forEach { line ->
            val s = registry.parse(line) ?: return@forEach
            val tag = when (s) { is GGA -> s.timeRaw; is ETC -> s.timeRaw; else -> null }
            val before = clockMs
            EtcFields.parseTimeOfDay(tag)?.let { clockMs = maxOf(clockMs, Math.round(it * 1000)) }
            lineInEpoch = if (clockMs > before) 0 else lineInEpoch + 1
            val at = clockMs + lineInEpoch
            when (s) {
                is GGA -> { settle(); pending = s to at }
                is ETC -> tracker.onEtc(s, at)
                else -> Unit
            }
        }
        settle()
        return out
    }

    @Test fun `compensated output declared on firmware 34_10 - one pole-tip occupation`() {
        val epochs = occupy(CompensatedNmeaOutput.ENABLED, "34.10")
        assertTrue(epochs.size > 100)
        val accepted = epochs.filter { it.decision == Decision.Accept }
        assertTrue("most epochs are matched pole tips", accepted.size > epochs.size * 9 / 10)
        assertTrue(accepted.all { it.reference == EpochReference.POLE_TIP })
        assertTrue("no stop", epochs.none { it.decision is Decision.Stop })
    }

    @Test fun `compensated output disabled - antenna occupation, never pole tip`() {
        val epochs = occupy(CompensatedNmeaOutput.DISABLED, "34.10")
        assertTrue(epochs.all { it.reference == EpochReference.ANTENNA })
        assertTrue(epochs.all { it.decision == Decision.Accept })
    }

    @Test fun `output unknown with the tilt engine on - nothing averaged, the occupation stops`() {
        val epochs = occupy(CompensatedNmeaOutput.UNKNOWN, "34.10")
        assertTrue(epochs.none { it.decision == Decision.Accept })
        val stop = epochs.first { it.decision is Decision.Stop }.decision as Decision.Stop
        assertEquals(OccupationReferenceGate.StopReason.MAY_BE_COMPENSATED, stop.reason)
    }

    @Test fun `old firmware with compensation declared - never a pole tip`() {
        val epochs = occupy(CompensatedNmeaOutput.ENABLED, "34.6")
        assertTrue(epochs.none { it.reference == EpochReference.POLE_TIP })
        assertTrue(epochs.none { it.decision == Decision.Accept })
    }

    @Test fun `ETC under a no-IMU model is never averaged as a confirmed antenna`() {
        val epochs = occupy(CompensatedNmeaOutput.UNKNOWN, "34.10", model = EmlidReachModel.RS2_PLUS)
        assertTrue(epochs.none { it.reference == EpochReference.ANTENNA || it.reference == EpochReference.POLE_TIP })
    }

    @Test fun `mapping of every classification to the neutral reference`() {
        fun r(ref: PositionReference, may: Boolean = false) =
            EmlidPositionReference.Result(ref, EmlidPositionReference.Reason.TILT_OFF, mayBeCompensated = may)
        assertEquals(EpochReference.ANTENNA, EmlidEpochReference.of(r(PositionReference.ANTENNA)))
        assertEquals(EpochReference.POLE_TIP, EmlidEpochReference.of(r(PositionReference.RECEIVER_COMPENSATED_POLE_TIP)))
        assertEquals(EpochReference.MAY_BE_COMPENSATED, EmlidEpochReference.of(r(PositionReference.UNKNOWN, may = true)))
        assertEquals(EpochReference.ANTENNA_UNCERTAIN, EmlidEpochReference.of(r(PositionReference.UNKNOWN)))
    }

    /** SYNTHETIC RS4 stream with drops, stale ETC, state changes and warnings: never a mixed average. */
    @Test fun `synthetic fault transitions never mix references in one occupation`() {
        for (output in CompensatedNmeaOutput.entries) {
            val epochs = occupy(output, "34.10", resource = "/nmea/synthetic/SYNTHETIC_rs4_mixed_faults.nmea")
            assertTrue(epochs.isNotEmpty())
            // Up to the first stop, every averaged epoch belongs to one group.
            val untilStop = epochs.takeWhile { it.decision !is Decision.Stop }
            val groups = untilStop.filter { it.decision == Decision.Accept }.map {
                if (it.reference == EpochReference.POLE_TIP) "pole" else if (it.reference == EpochReference.NOT_APPLICABLE) "n/a" else "antenna"
            }.toSet()
            assertTrue("$output mixed $groups", groups.size <= 1)
            assertTrue("$output never averages a possibly compensated epoch",
                untilStop.none { it.decision == Decision.Accept && it.reference == EpochReference.MAY_BE_COMPENSATED })
        }
    }
}
