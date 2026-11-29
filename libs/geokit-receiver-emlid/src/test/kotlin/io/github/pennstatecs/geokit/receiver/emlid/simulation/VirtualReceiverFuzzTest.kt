package io.github.pennstatecs.geokit.receiver.emlid.simulation

import io.github.pennstatecs.geokit.gnss.nmea.NmeaWriter
import io.github.pennstatecs.geokit.gnss.simulation.ReceiverEventKind
import io.github.pennstatecs.geokit.gnss.simulation.ReceiverScenario
import io.github.pennstatecs.geokit.gnss.simulation.ReceiverScenarioCodec
import io.github.pennstatecs.geokit.gnss.simulation.ReceiverScenarioEvent
import io.github.pennstatecs.geokit.receiver.emlid.nmea.EtcNotification
import io.github.pennstatecs.geokit.receiver.emlid.nmea.EtcStateCode
import io.github.pennstatecs.geokit.receiver.emlid.tilt.CompensatedNmeaOutput
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.util.Random

/**
 * Deterministic adversarial input (Phase O): corrupted / truncated / delimiter-mangled / NaN / oversized sentences and
 * random connection event sequences through the real chain. Malformed data must never crash processing, produce a
 * non-finite or out-of-range fix, publish or admit a fix of a non-current connection, or let one connection's evidence
 * reach another.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class VirtualReceiverFuzzTest {
    private val day0: Instant = VirtualReceiverHarness.DAY0

    private fun validLines(k: Int, rnd: Random): List<String> {
        val t = day0.plusMillis(k * 1000L)
        val lat = 41.0 + rnd.nextGaussian() * 1e-6; val lon = -76.0 + rnd.nextGaussian() * 1e-6
        return listOf(
            NmeaWriter.gga(t, lat, lon, if (rnd.nextInt(5) == 0) 5 else 4, 20, 0.7, 183.0, -33.0, 1.0),
            NmeaWriter.gst(t, 0.02, 0.012, 0.01, 10.0, 0.01, 0.01, 0.02),
            EmlidEtcWriter.etc(t, SyntheticEtc(EtcStateCode.COMPENSATING, EtcNotification.NONE, 120.0, 45.0, 10.0, 0.01, 0.01, 0.02)),
        )
    }

    private fun mutate(line: String, rnd: Random): String = when (rnd.nextInt(9)) {
        0 -> line                                                                   // intact
        1 -> { val c = line.toCharArray(); val i = 1 + rnd.nextInt(c.size - 1); c[i] = (33 + rnd.nextInt(94)).toChar(); String(c) }
        2 -> line.substring(0, 1 + rnd.nextInt(line.length - 1))                    // truncated
        3 -> line.replaceFirst(",", ",,")                                          // duplicated delimiter
        4 -> line.replace(Regex("\\d+\\.\\d+"), listOf("NaN", "Infinity", "-1e309", "1e999", "")[rnd.nextInt(5)])
        5 -> "\$GPXXX," + line.substringAfter(',')                                  // unexpected tag
        6 -> line + "x".repeat(rnd.nextInt(5000))                                    // oversized
        7 -> line.substringBefore('*') + "*ZZ"                                       // invalid checksum syntax
        else -> line.replace("GNGGA", "GNGGA,9999999.99")                           // invalid UTC
    }

    @Test fun `malformed sentences and random connection events never corrupt processing`() = runTest {
        repeat(20) { round ->
            val rnd = Random(20261129L + round)
            val h = VirtualReceiverHarness(this, output = CompensatedNmeaOutput.ENABLED)
            val events = ArrayList<ReceiverScenarioEvent>()
            var gen = 1L; var t = 0L
            events += ReceiverScenarioEvent(t, gen, ReceiverEventKind.CONNECT, null)
            val connectTimes = mutableMapOf(1L to 0L)
            for (k in 0 until 60) {
                t += 1000
                if (rnd.nextInt(12) == 0) { gen++; events += ReceiverScenarioEvent(t, gen, ReceiverEventKind.CONNECT, null); connectTimes[gen] = t }
                if (rnd.nextInt(20) == 0) events += ReceiverScenarioEvent(t, gen, ReceiverEventKind.DISCONNECT, null)
                for ((j, l) in validLines(k, rnd).withIndex()) {
                    val g = if (gen > 1 && rnd.nextInt(10) == 0) gen - 1 else gen       // stale delivery
                    val text = mutate(l, rnd).filter { it in ' '..'~' }.ifEmpty { "\$" }
                    events += ReceiverScenarioEvent(t + 40L * j, g, ReceiverEventKind.LINE, text)
                }
            }
            val occ = h.startOccupation()
            h.play(ReceiverScenario(events)); h.advanceTo(h.startMs + t + 2_000)
            for (f in h.published) {
                assertTrue(f.latDeg in -90.0..90.0 && f.lonDeg in -180.0..180.0 && f.latDeg.isFinite() && f.lonDeg.isFinite())
                assertTrue(f.altEllipsoidalM?.isFinite() != false)
                assertTrue("published with its delivering generation", f.provenance?.connectionGeneration != null)
            }
            // Every averaged fix arrived on a connection while that connection was the latest one.
            for (f in occ.averaged) {
                val g = f.provenance!!.connectionGeneration!!; val arrival = f.provenance!!.arrivalMonotonicMs!!
                val next = h.connectedAt[g + 1]
                assertTrue("round $round: gen $g fix at $arrival after gen ${g + 1} connected at $next", next == null || arrival < next)
            }
            // The codec round-trips even these hostile traces byte for byte.
            val enc = ReceiverScenarioCodec.encode(ReceiverScenario(events))
            assertTrue(ReceiverScenarioCodec.encode(ReceiverScenarioCodec.decode(enc)) == enc)
        }
    }
}
