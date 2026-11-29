package io.github.pennstatecs.geokit.gnss.nmea.parse

/** Writer-confined raw line statistics, independent of parsing, transport and persistence.
 * Only explicitly selected formatter names get their own counters; other lines are grouped together.
 */
public class NmeaStreamStatistics(formatters: Set<String>) {
    private val counts = formatters.associateWith { 0L }.toMutableMap()
    private var other = 0L
    public var sentences: Long = 0; private set
    public var bytes: Long = 0; private set
    public var checksumValid: Long = 0; private set
    public var checksumInvalid: Long = 0; private set
    public var malformed: Long = 0; private set

    public fun add(line: String, writtenBytes: Int) {
        require(writtenBytes >= 0)
        val type = NmeaFraming.formatter(line)
        if (type != null && counts.containsKey(type)) counts[type] = counts.getValue(type)+1
        else other++
        sentences++
        bytes += writtenBytes
        when (NmeaFraming.check(line)) {
            NmeaFrameStatus.VALID -> checksumValid++
            NmeaFrameStatus.CHECKSUM_MISMATCH -> checksumInvalid++
            NmeaFrameStatus.MALFORMED -> malformed++
        }
    }

    /** Null selects the aggregate of untracked formatter names. */
    public fun count(formatter: String?): Long = if (formatter == null) other else counts[formatter] ?: 0L
}
