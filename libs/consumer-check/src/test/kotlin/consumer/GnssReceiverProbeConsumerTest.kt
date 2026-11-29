package consumer

import io.github.pennstatecs.geokit.gnss.link.probe.NmeaLineClass
import io.github.pennstatecs.geokit.gnss.link.probe.NmeaProbeClassifier
import io.github.pennstatecs.geokit.gnss.link.probe.NmeaProbeConfig
import io.github.pennstatecs.geokit.gnss.link.probe.NmeaProbeEnd
import io.github.pennstatecs.geokit.gnss.link.probe.NmeaProbeVerdict
import io.github.pennstatecs.geokit.gnss.link.probe.NmeaTcpProbe
import io.github.pennstatecs.geokit.gnss.nmea.parse.DefaultNmeaRegistry
import io.github.pennstatecs.geokit.receiver.emlid.nmea.EmlidNmea
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ServerSocket
import kotlin.concurrent.thread

/**
 * An outside project testing "is there an NMEA receiver on host:port?" with the published geokit-gnss probe: its own
 * timeouts, the live registry configuration, and vendor sentences from a receiver module's parsers.
 */
class GnssReceiverProbeConsumerTest {

    private val gga = "\$GNGGA,123519,4807.038,N,01131.000,E,1,08,0.9,545.4,M,46.9,M,,*59"

    @Test fun `probe a loopback receiver`() {
        ServerSocket(0).use { server ->
            thread(isDaemon = true) {
                runCatching { server.accept().use { s -> s.getOutputStream().write("$gga\r\n".toByteArray()); Thread.sleep(500) } }
            }
            val registry = DefaultNmeaRegistry.create(verifyChecksum = true, requireChecksum = true,
                extraParsers = EmlidNmea.parsers)
            val config = NmeaProbeConfig(connectTimeoutMs = 2_000, observationWindowMs = 3_000, readTimeoutMs = 1_000)
            val result = runBlocking { NmeaTcpProbe(registry, config).probe("127.0.0.1", server.localPort) }
            assertEquals(NmeaProbeVerdict.NMEA_WITH_POSITION, result.verdict)
            assertEquals(NmeaProbeEnd.POSITION_RECEIVED, result.end)
            assertTrue(result.reachable)
            assertEquals(1, result.counters.positionSentences)
        }
    }

    @Test fun `classify lines without a socket`() {
        val c = NmeaProbeClassifier(DefaultNmeaRegistry.create(verifyChecksum = true, requireChecksum = true))
        assertEquals(NmeaLineClass.POSITION, c.offer(gga))
        assertEquals(NmeaLineClass.MALFORMED, c.offer("\$not nmea"))
        assertEquals(NmeaProbeVerdict.NMEA_WITH_POSITION, c.verdict())
    }
}
