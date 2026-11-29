package io.github.pennstatecs.geokit.gnss.link.probe

import io.github.pennstatecs.geokit.gnss.nmea.parse.NmeaFrameStatus
import io.github.pennstatecs.geokit.gnss.nmea.parse.NmeaFraming
import io.github.pennstatecs.geokit.gnss.nmea.parse.NmeaRegistry
import io.github.pennstatecs.geokit.gnss.nmea.sentence.GGA
import io.github.pennstatecs.geokit.gnss.nmea.sentence.NmeaSentence
import io.github.pennstatecs.geokit.gnss.nmea.sentence.RMC

/** What one probed line is ([NmeaProbeClassifier.offer]). */
public enum class NmeaLineClass {
    /** Blank after trimming (e.g. a stray `\r\n`): not counted as data. */
    EMPTY,
    /** Valid NMEA (framing + checksum + parsed by the registry) carrying a position: GGA with a fix, RMC active. */
    POSITION,
    /** Valid GGA / RMC that explicitly reports no position (GGA quality 0 or no coordinates, RMC status V). */
    EXPLICIT_NO_POSITION,
    /** Valid NMEA that says nothing about the position (GSV, GSA, ZDA, GST, a vendor sentence…). */
    NO_POSITION_INFO,
    /**
     * Well framed with a matching checksum, but the registry returned no sentence: no parser is registered for that
     * type, or the parser rejected its fields. The registry does not say which, so the two are not distinguished.
     */
    UNRECOGNISED,
    /** Well framed, but the checksum does not match (or is missing where the shape requires it: see [MALFORMED]). */
    BAD_CHECKSUM,
    /**
     * Starts with `$` but is not a well-framed sentence: non-printable characters, no `*hh` at the very end, an
     * address that is not 3–10 upper-case letters/digits starting with a letter, no comma-separated field, a
     * truncated line, or a line longer than the reader's limit.
     */
    MALFORMED,
    /** A non-blank line that does not start with `$`: binary data (RTCM, UBX…) or other text. Never claimed as RTCM. */
    NON_NMEA,
}

/** The overall verdict of a probe or of a classifier's evidence ([NmeaProbeClassifier.verdict], [NmeaProbeResult]). */
public enum class NmeaProbeVerdict {
    /** The TCP connection could not be established (refused, unreachable, connect timeout, invalid address). */
    CONNECTION_FAILED,
    /** Connected, but no non-blank line arrived (window elapsed or the peer closed without sending). */
    CONNECTED_NO_DATA,
    /** At least one valid NMEA sentence with a position. */
    NMEA_WITH_POSITION,
    /**
     * Valid NMEA, but no position: an explicit no-fix GGA/RMC, or only sentences that say nothing about the position.
     * The receiver is reachable; reachability never requires a fix, let alone RTK.
     */
    NMEA_WITHOUT_POSITION,
    /** Only well-framed, checksum-valid sentences that the registry does not parse (see [NmeaLineClass.UNRECOGNISED]). */
    UNRECOGNISED_NMEA,
    /** `$` sentences arrived, the best of them well framed but with checksum mismatches. */
    BAD_CHECKSUM,
    /** `$` lines arrived, none of them well framed. */
    MALFORMED_NMEA,
    /** Only non-blank data that does not look like NMEA text (binary, RTCM, another protocol). */
    NON_NMEA_DATA,
    /** Connected, but reading failed before any non-blank line arrived (connection reset…). */
    READ_FAILED;

    /** The port streams NMEA the registry can read, with or without a position. */
    public val reachable: Boolean get() = this == NMEA_WITH_POSITION || this == NMEA_WITHOUT_POSITION
}

/**
 * Diagnostic counters of a probe. [lines] counts non-blank lines offered to the classifier; [bytes], [partialLines]
 * (a trailing line without a newline when reading ended) and [overlongLines] are filled by [NmeaTcpProbe] (a bare
 * [NmeaProbeClassifier] counts overlong lines it is told about and leaves [bytes] / [partialLines] at 0).
 */
public data class NmeaProbeCounters(
    val bytes: Long = 0,
    val lines: Int = 0,
    val validSentences: Int = 0,
    val positionSentences: Int = 0,
    val explicitNoPositionSentences: Int = 0,
    val unrecognisedSentences: Int = 0,
    val badChecksumLines: Int = 0,
    val malformedLines: Int = 0,
    val nonNmeaLines: Int = 0,
    val overlongLines: Int = 0,
    val partialLines: Int = 0,
)

/**
 * Classifies the lines read by a receiver probe and keeps the evidence. One instance per probe; not thread-safe.
 *
 * The layers it keeps apart, in order: framing ([NmeaFraming.check] plus a stricter address/field shape), checksum,
 * parser support (the injected [registry] parses the line), and position (a parsed GGA/RMC reports one, explicitly
 * reports none, or the sentence does not say). Vendor sentences count as valid NMEA when the caller's registry has
 * parsers for them; this class names no vendor.
 *
 * Use the same registry configuration as the live stream (typically `DefaultNmeaRegistry.create(verifyChecksum =
 * true, requireChecksum = true, extraParsers = …)`) so the probe accepts exactly what the live pipeline accepts.
 * Parsing is the registry's and unchanged; this only reads the result.
 */
public class NmeaProbeClassifier(private val registry: NmeaRegistry) {

    private var lines = 0
    private var valid = 0
    private var position = 0
    private var explicitNone = 0
    private var unrecognised = 0
    private var badChecksum = 0
    private var malformed = 0
    private var nonNmea = 0
    private var overlong = 0

    /** True once a valid GGA/RMC explicitly reported no position. */
    public val sawExplicitNoPosition: Boolean get() = explicitNone > 0

    /** True when any non-blank line was offered. */
    public val hasEvidence: Boolean get() = lines > 0

    /** A snapshot of the counters (bytes and partial lines are the reader's: 0 here). */
    public val counters: NmeaProbeCounters
        get() = NmeaProbeCounters(
            lines = lines, validSentences = valid, positionSentences = position,
            explicitNoPositionSentences = explicitNone, unrecognisedSentences = unrecognised,
            badChecksumLines = badChecksum, malformedLines = malformed, nonNmeaLines = nonNmea, overlongLines = overlong,
        )

    /**
     * Classifies one line (surrounding whitespace and `\r` are ignored) and records it. [truncated] = the reader cut
     * the line at its length limit: it is counted as overlong and classified only by its first character (MALFORMED
     * for `$`, NON_NMEA otherwise), never parsed.
     */
    @JvmOverloads
    public fun offer(rawLine: String, truncated: Boolean = false): NmeaLineClass {
        val line = rawLine.trim()
        if (line.isEmpty()) return NmeaLineClass.EMPTY
        lines++
        if (truncated) overlong++
        val cls = when {
            line[0] != '$' -> NmeaLineClass.NON_NMEA
            truncated -> NmeaLineClass.MALFORMED
            else -> classifyDollar(line)
        }
        when (cls) {
            NmeaLineClass.POSITION -> { valid++; position++ }
            NmeaLineClass.EXPLICIT_NO_POSITION -> { valid++; explicitNone++ }
            NmeaLineClass.NO_POSITION_INFO -> valid++
            NmeaLineClass.UNRECOGNISED -> unrecognised++
            NmeaLineClass.BAD_CHECKSUM -> badChecksum++
            NmeaLineClass.MALFORMED -> malformed++
            NmeaLineClass.NON_NMEA -> nonNmea++
            NmeaLineClass.EMPTY -> Unit
        }
        return cls
    }

    /**
     * The verdict from the evidence so far. Precedence: a position, then valid NMEA without one, then the most
     * NMEA-like failure (unrecognised, bad checksum, malformed), then non-NMEA data, else no data.
     */
    public fun verdict(): NmeaProbeVerdict = when {
        position > 0 -> NmeaProbeVerdict.NMEA_WITH_POSITION
        valid > 0 -> NmeaProbeVerdict.NMEA_WITHOUT_POSITION
        unrecognised > 0 -> NmeaProbeVerdict.UNRECOGNISED_NMEA
        badChecksum > 0 -> NmeaProbeVerdict.BAD_CHECKSUM
        malformed > 0 -> NmeaProbeVerdict.MALFORMED_NMEA
        nonNmea > 0 -> NmeaProbeVerdict.NON_NMEA_DATA
        else -> NmeaProbeVerdict.CONNECTED_NO_DATA
    }

    private fun classifyDollar(line: String): NmeaLineClass {
        val frame = NmeaFraming.check(line)
        if (frame == NmeaFrameStatus.MALFORMED || !hasProbeShape(line)) return NmeaLineClass.MALFORMED
        if (frame == NmeaFrameStatus.CHECKSUM_MISMATCH) return NmeaLineClass.BAD_CHECKSUM
        // The registry never throws by contract; a misbehaving extra parser must not end the probe.
        val sentence = try { registry.parse(line) } catch (_: RuntimeException) { null }
            ?: return NmeaLineClass.UNRECOGNISED
        return when (positionOf(sentence)) {
            true -> NmeaLineClass.POSITION
            false -> NmeaLineClass.EXPLICIT_NO_POSITION
            null -> NmeaLineClass.NO_POSITION_INFO
        }
    }

    public companion object {
        /**
         * True: the sentence carries a position; false: it explicitly reports none; null: it does not say. GGA needs
         * quality > 0 and both coordinates; the RMC parser keeps coordinates only for status A (active).
         */
        @JvmStatic
        public fun positionOf(sentence: NmeaSentence): Boolean? = when (sentence) {
            is GGA -> (sentence.fixQuality ?: 0) > 0 && sentence.lat != null && sentence.lon != null
            is RMC -> sentence.lat != null && sentence.lon != null
            else -> null
        }

        /** Address of 3–10 upper-case letters/digits starting with a letter, followed by a comma (at least one field). */
        private fun hasProbeShape(line: String): Boolean {
            val address = NmeaFraming.address(line) ?: return false
            if (address.length !in 3..10 || address[0] !in 'A'..'Z') return false
            if (!address.all { it in 'A'..'Z' || it in '0'..'9' }) return false
            return line.length > address.length + 1 && line[address.length + 1] == ','
        }
    }
}
