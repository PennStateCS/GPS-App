package io.github.pennstatecs.geokit.gnss.time

import io.github.pennstatecs.geokit.gnss.model.Fix
import io.github.pennstatecs.geokit.gnss.model.TimestampSource
import java.time.Instant

/** One observation of the host clock against a GNSS timestamp ([HostClockOffset.observe]). */
public sealed interface HostClockObservation {
    /** Where the observation's timestamp came from. */
    public val source: TimestampSource

    /**
     * The timestamp is GNSS time (receiver date and time), so an offset can be stated: [hostMinusGnssMs] = host wall
     * clock − GNSS time, in milliseconds (positive: the host clock reads later).
     */
    public data class Measured(override val source: TimestampSource, val hostMinusGnssMs: Long) : HostClockObservation

    /** The timestamp is device-derived or of unknown origin: no offset is claimed. */
    public data class Untrusted(override val source: TimestampSource) : HostClockObservation
}

/**
 * Observed host clock vs GNSS time. Only timestamps whose date and time come from the receiver count
 * ([TimestampSource.NMEA_ZDA], [TimestampSource.GNSS_PROVIDER]); a [TimestampSource.DEVICE] time (the host's own clock,
 * or a GNSS time of day on a host-supplied date) or an [TimestampSource.UNKNOWN] one would compare the host clock with
 * itself, so it yields [HostClockObservation.Untrusted].
 *
 * The offset is measured when the host *receives* the observation, so it includes the delivery latency (receiver
 * output delay, transport, parsing, epoch fusion: typically a few hundred ms, and jittery). It is not the hardware
 * clock error of either clock. Thresholds, hysteresis and wording are the caller's.
 */
public object HostClockOffset {

    /** True when [source] is GNSS time (receiver date and time), so an offset against it means something. */
    @JvmStatic
    public fun isGnssTime(source: TimestampSource): Boolean =
        source == TimestampSource.NMEA_ZDA || source == TimestampSource.GNSS_PROVIDER

    /** Compares [hostWallClockMs] (epoch milliseconds, read when the observation arrived) with [observationTimeUtc]. */
    @JvmStatic
    public fun observe(observationTimeUtc: Instant, source: TimestampSource, hostWallClockMs: Long): HostClockObservation =
        if (isGnssTime(source)) HostClockObservation.Measured(source, hostWallClockMs - observationTimeUtc.toEpochMilli())
        else HostClockObservation.Untrusted(source)

    /** [observe] for a fix's [Fix.timeUtc] and [Fix.timestampSource]. */
    @JvmStatic
    public fun observe(fix: Fix, hostWallClockMs: Long): HostClockObservation =
        observe(fix.timeUtc, fix.timestampSource, hostWallClockMs)
}
