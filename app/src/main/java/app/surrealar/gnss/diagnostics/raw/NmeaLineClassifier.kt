package app.surrealar.gnss.diagnostics.raw

import io.github.pennstatecs.geokit.gnss.nmea.parse.NmeaFraming
import io.github.pennstatecs.geokit.gnss.nmea.parse.NmeaFrameStatus

/**
 * Read-only classification of one recorded NMEA line for the raw-recording statistics. It never changes
 * the line and is independent of the NMEA parsers — it only looks at the text (geokit's NmeaFraming), so a
 * sentence the parsers reject is still counted (and recorded) exactly as received.
 *
 * - Type: talker-agnostic, from the address field (`$GNGGA`, `$GPGGA` → GGA; `$GNETC` → ETC). A proprietary
 *   address (`$P…`) is [SentenceType.OTHER].
 * - Checksum: XOR of the characters between `$` and `*`, compared with the two hex digits after `*`.
 * - Malformed: not `$`-prefixed, no address, non-printable / non-ASCII characters, or no `*hh` ending.
 *   A malformed line is not checksum-checked (it is counted as malformed only).
 */
object NmeaLineClassifier {

    /** Sentence types counted separately; everything else is [OTHER]. */
    enum class SentenceType { GGA, RMC, GST, ETC, EBP, OTHER }

    /** Checksum outcome of a structurally valid line. */
    enum class ChecksumStatus { VALID, INVALID, MALFORMED }

    data class Result(val type: SentenceType, val checksum: ChecksumStatus)

    fun classify(line: String): Result = Result(typeOf(line), checksumOf(line))

    /** Talker-agnostic sentence type from the address field (geokit's NmeaFraming.formatter); proprietary → OTHER. */
    fun typeOf(line: String): SentenceType = when (NmeaFraming.formatter(line)) {
        "GGA" -> SentenceType.GGA
        "RMC" -> SentenceType.RMC
        "GST" -> SentenceType.GST
        "ETC" -> SentenceType.ETC
        "EBP" -> SentenceType.EBP
        else -> SentenceType.OTHER
    }

    /** Verifies the checksum on the text only (geokit's strict NmeaFraming.check); the caller's line is not modified. */
    fun checksumOf(line: String): ChecksumStatus = when (NmeaFraming.check(line)) {
        NmeaFrameStatus.VALID -> ChecksumStatus.VALID
        NmeaFrameStatus.CHECKSUM_MISMATCH -> ChecksumStatus.INVALID
        NmeaFrameStatus.MALFORMED -> ChecksumStatus.MALFORMED
    }
}
