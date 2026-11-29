package io.github.pennstatecs.geokit.receiver.emlid.simulation

import io.github.pennstatecs.geokit.gnss.bus.adapters.NmeaFuser
import io.github.pennstatecs.geokit.gnss.model.Provider
import io.github.pennstatecs.geokit.gnss.nmea.NmeaWriter
import io.github.pennstatecs.geokit.gnss.nmea.parse.DefaultNmeaRegistry
import io.github.pennstatecs.geokit.gnss.simulation.ReceiverEventKind
import io.github.pennstatecs.geokit.gnss.simulation.ReceiverScenario
import io.github.pennstatecs.geokit.gnss.simulation.ReceiverScenarioCodec
import io.github.pennstatecs.geokit.gnss.simulation.ReceiverScenarioEvent
import io.github.pennstatecs.geokit.receiver.emlid.nmea.EmlidNmea
import io.github.pennstatecs.geokit.receiver.emlid.nmea.EtcNotification
import io.github.pennstatecs.geokit.receiver.emlid.nmea.EtcStateCode
import io.github.pennstatecs.geokit.receiver.emlid.tilt.EmlidTiltAssociator
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.time.Instant

/**
 * Development performance baseline (Phase P). Runs only with GEOKIT_BENCH=1 (never in CI; no timing assertions):
 *   $env:GEOKIT_BENCH=1; .\gradlew.bat -p libs :geokit-receiver-emlid:test --tests "*SimulationPerformanceBaseline*" -i
 * Method: each operation is warmed up (same workload, discarded), then timed over 5 repetitions with System.nanoTime;
 * the median throughput is printed. A development baseline, not a performance guarantee.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SimulationPerformanceBaseline {
    private fun bench(name: String, ops: Int, block: () -> Unit) {
        block()
        val times = (1..5).map { val t = System.nanoTime(); block(); (System.nanoTime() - t) / 1e9 }.sorted()
        println("BENCH %-38s %10.0f ops/s (median of 5, %d ops)".format(name, ops / times[2], ops))
    }

    @Test fun baseline() = runTest {
        assumeTrue(System.getenv("GEOKIT_BENCH") == "1")
        println("BENCH JVM ${System.getProperty("java.vm.name")} ${System.getProperty("java.version")}, " +
            "${Runtime.getRuntime().availableProcessors()} CPUs, os ${System.getProperty("os.name")}")
        val t0 = Instant.parse("2026-11-28T17:00:00Z")
        val n = 20_000
        val gga = List(n) { NmeaWriter.gga(t0.plusMillis(it * 200L), 41.0 + it * 1e-9, -76.0, 4, 20, 0.7, 183.0, -33.0, 1.0) }
        val etc = List(n) { EmlidEtcWriter.etc(t0.plusMillis(it * 200L), SyntheticEtc(EtcStateCode.COMPENSATING, EtcNotification.NONE, 120.0, 45.0, 10.0, 0.01, 0.01, 0.02)) }
        bench("NmeaWriter.gga", n) { for (i in 0 until n) NmeaWriter.gga(t0.plusMillis(i * 200L), 41.0, -76.0, 4, 20, 0.7, 183.0, -33.0, 1.0) }
        bench("EmlidEtcWriter.etc", n) { for (i in 0 until n) EmlidEtcWriter.etc(t0, SyntheticEtc(EtcStateCode.COMPENSATING, EtcNotification.NONE, 120.0, 45.0, 10.0, 0.01, 0.01, 0.02)) }
        val registry = DefaultNmeaRegistry.create(verifyChecksum = true, requireChecksum = true, extraParsers = EmlidNmea.parsers)
        bench("strict registry parse (GGA)", n) { for (l in gga) registry.parse(l) }
        bench("NmeaFuser.accept (GGA, provenance)", n) {
            val f = NmeaFuser(Provider.EXTERNAL_TCP, registry, onFix = {}, onGsv = {})
            for ((i, l) in gga.withIndex()) f.accept(l, i.toLong(), 1)
        }
        val text = (gga + etc).joinToString("\r\n") + "\r\n"
        bench("BufferedReader.readLine reference", 2 * n) {
            val r = java.io.BufferedReader(java.io.StringReader(text))
            var c = 0; while (r.readLine() != null) c++
        }
        var now = 0L
        val etcSentences = etc.map { registry.parse(it)!! }
        bench("EmlidTiltAssociator onSentence+associateNow", n) {
            val a = EmlidTiltAssociator({ now }, 300)
            for (i in 0 until n) { now += 200; a.onSentence(etcSentences[i]) }
        }
        val events = ArrayList<ReceiverScenarioEvent>().apply {
            add(ReceiverScenarioEvent(0, 1, ReceiverEventKind.CONNECT, null))
            for (i in 0 until n) { add(ReceiverScenarioEvent(1_000L + i * 200, 1, ReceiverEventKind.LINE, gga[i])); add(ReceiverScenarioEvent(1_080L + i * 200, 1, ReceiverEventKind.LINE, etc[i])) }
        }
        val scenario = ReceiverScenario(events)
        bench("ReceiverScenarioCodec encode+decode events", events.size) { ReceiverScenarioCodec.decode(ReceiverScenarioCodec.encode(scenario)) }
        val small = ReceiverScenario(events.take(2_001))
        bench("virtual receiver replay events (harness)", small.events.size) {
            val h = VirtualReceiverHarness(this@runTest); h.play(small)
        }
    }
}
