package app.surrealar.receiver.selection

import app.surrealar.gnss.external.LiveNmeaRegistry
import app.surrealar.receiver.ReceiverHttpProbe
import app.surrealar.util.DevLog
import io.github.pennstatecs.geokit.gnss.link.probe.NmeaProbeConfig
import io.github.pennstatecs.geokit.gnss.link.probe.NmeaProbeResult
import io.github.pennstatecs.geokit.gnss.link.probe.NmeaTcpProbe

/**
 * The connection test behind test-before-switch. [tcp] opens its own short-lived socket to the NMEA port (the live
 * stream, TcpNmeaSource, is not touched); [http] asks the Emlid HTTP API whether a receiver is there and is called
 * for Emlid profiles only (never for Generic NMEA receivers).
 */
interface ReceiverProbe {
    suspend fun tcp(host: String, port: Int): TcpProbeResult
    suspend fun http(host: String): Boolean
}

/**
 * The real probes: the TCP sniff is geokit's [NmeaTcpProbe] (own socket, bounded reads, cancellation closes the
 * socket) with the live stream's registry ([LiveNmeaRegistry]: checksum required, every profile's vendor parsers),
 * so the test accepts exactly what the live source accepts. The app supplies the timings and maps the verdict to its
 * [TcpProbeResult]; the Emlid HTTP check stays app-side.
 */
object SocketReceiverProbe : ReceiverProbe {
    private const val TAG = "ReceiverProbe"

    /** Connect 4 s, read for up to 5 s, at most 3 s per blocking read (the field-tested values). */
    val CONFIG = NmeaProbeConfig(connectTimeoutMs = 4_000, observationWindowMs = 5_000L, readTimeoutMs = 3_000)

    /**
     * Ends early on a valid sentence with a position, or on a valid GGA/RMC that reports no position; otherwise the
     * window (or the end of the stream) decides. Cancelling the caller closes the socket at once.
     */
    override suspend fun tcp(host: String, port: Int): TcpProbeResult {
        val result = NmeaTcpProbe(LiveNmeaRegistry.create(), CONFIG).probe(host, port)
        DevLog.d(TAG) { describe(port, result) }
        return TcpProbeResult.from(result.verdict)
    }

    /** One debug line: verdict, why reading stopped, counters, and the failure type (never its message or data). */
    internal fun describe(port: Int, r: NmeaProbeResult): String {
        val c = r.counters
        return "TCP probe port=$port verdict=${r.verdict} end=${r.end} ms=${r.elapsedMs} bytes=${c.bytes} " +
            "lines=${c.lines} valid=${c.validSentences} position=${c.positionSentences} " +
            "unrecognised=${c.unrecognisedSentences} badChecksum=${c.badChecksumLines} malformed=${c.malformedLines} " +
            "other=${c.nonNmeaLines} overlong=${c.overlongLines}" +
            (r.failure?.let { " failure=${it.javaClass.simpleName}" } ?: "")
    }

    /** Emlid only: a 200-range answer on `/info` or `/status` means a Reach is at [host]. */
    override suspend fun http(host: String): Boolean = ReceiverHttpProbe.statusApiReachable(host)
}
