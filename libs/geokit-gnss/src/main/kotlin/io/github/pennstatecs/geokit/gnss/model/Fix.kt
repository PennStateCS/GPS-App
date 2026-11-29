package io.github.pennstatecs.geokit.gnss.model

import io.github.pennstatecs.geokit.gnss.receiver.AccuracyClass
import java.time.Instant

/**
 * Single GNSS position/time observation normalized for the app.
 * Fields are intentionally explicit so UI doesn't guess at semantics.
 *
 * Units are in the names (Deg, M, S, Mps). `null` always means "unknown / not reported", never 0.
 * Horizontal accuracy [hAccM] is a **68 % radius**; vertical accuracy [vAccM] and the per-axis
 * standard deviations are **1σ**.
 *
 * @property provider GNSS data source: [Provider.INTERNAL] (the device's own GNSS) or an external receiver.
 * @property timeUtc UTC time of the fix (GNSS time where available, else the device clock).
 * @property timestampSource where [timeUtc] came from.
 * @property latDeg latitude, decimal degrees, in the feed's datum (WGS84/ITRF for the app).
 * @property lonDeg longitude, decimal degrees, in the feed's datum.
 * @property altEllipsoidalM height above the ellipsoid, metres (= [altMslM] + [geoidSeparationM]).
 * @property altMslM height above mean sea level as reported (GGA), metres.
 * @property geoidSeparationM geoid separation N, metres; positive = geoid above the ellipsoid.
 * @property hDop horizontal dilution of precision (GGA).
 * @property vDop vertical dilution of precision (GSA).
 * @property pDop position dilution of precision (GSA).
 * @property hAccM horizontal accuracy, metres, as a 68 % radius (GST converted, or $..ACCURACY as reported).
 * @property vAccM vertical accuracy, metres, 1σ (GST altitude σ, or $..ACCURACY).
 * @property stdDevEastM east standard deviation, metres, 1σ (GST longitude σ).
 * @property stdDevNorthM north standard deviation, metres, 1σ (GST latitude σ).
 * @property stdDevUpM up standard deviation, metres, 1σ (GST altitude σ).
 * @property rtkStatus fix quality (NONE, DGPS, FLOAT, FIX, …).
 * @property satsUsed satellites used in the solution; null = not reported (never 0 for unknown).
 * @property satsVisible satellites in view, if known.
 * @property diffAgeS age of the differential corrections, seconds.
 * @property speedMps speed over ground, metres per second (RMC).
 * @property courseDeg course over ground, degrees true (RMC); null when the receiver leaves it blank.
 * @property correctionStationId differential/RTK base station ID, if reported.
 * @property multipathIndex multipath index, if reported.
 * @property rawNmeaSnapshot raw NMEA sentences behind this fix, if kept.
 * @property accuracyClass accuracy class of the receiver that produced the fix, stamped by the source
 *   from the active receiver profile; null = assume [AccuracyClass.defaultFor] the [provider].
 * @property receiverLabel human-readable receiver name from the active profile (e.g. "Emlid Reach RS2+");
 *   null = unknown (fall back to [Provider.label]).
 */
public data class Fix(
    val provider: Provider,
    val timeUtc: Instant,
    val timestampSource: TimestampSource,
    val latDeg: Double,
    val lonDeg: Double,
    val altEllipsoidalM: Double?,
    val altMslM: Double?,
    val geoidSeparationM: Double?,
    val hDop: Double?,
    val vDop: Double?,
    val pDop: Double?,
    val hAccM: Double?,
    val vAccM: Double?,
    val stdDevEastM: Double?,
    val stdDevNorthM: Double?,
    val stdDevUpM: Double?,
    val rtkStatus: RtkStatus,
    val satsUsed: Int?,
    val satsVisible: Int?,
    val diffAgeS: Double?,
    val speedMps: Double?,
    val courseDeg: Double?,
    val correctionStationId: String? = null,
    val multipathIndex: Double? = null,
    val rawNmeaSnapshot: List<String> = emptyList(),
    val accuracyClass: AccuracyClass? = null,
    val receiverLabel: String? = null,
    /**
     * How this observation was produced, carried with it through buffering, copies and replay. See [FixProvenance].
     *
     * `null` = nothing was recorded at all; it is never to be read as WGS84 or as any other default. Since
     * 2026-11-29 a fix fused from NMEA always carries a NON-null provenance, because the sentences themselves state
     * which measurements they supplied ([FixProvenance.measurements]), so in practice `null` now reaches a consumer
     * only for a fix constructed outside the fuser.
     *
     * A non-null provenance is NOT a statement that the reference frame is known. Every field is independently
     * nullable and null always means unknown: a non-null provenance whose [FixProvenance.sourceDatum] is null says
     * nothing about the datum, and a non-null [FixProvenance.measurements] tags only the fields the source actually
     * supplied. Consumers must test the individual field they care about, never the presence of the object.
     */
    val provenance: FixProvenance? = null,
    )

/**
 * Provenance of a [Fix] beyond what the NMEA fields say: the datum normalisation applied to it and when the host
 * received it. Immutable; copies of the fix keep it.
 *
 * @property sourceDatum datum the receiver output the position in (null = unknown). Set by
 *   [io.github.pennstatecs.geokit.gnss.datum.FixDatumNormalizer.normalize].
 * @property outputDatum datum the position is expressed in now; non-null exactly when the fix was normalised.
 * @property coordinateEpochYear decimal-year coordinate epoch the normalisation used (the fix's own time), when it
 *   transformed; distinct from the observation time ([Fix.timeUtc]) and from [arrivalMonotonicMs].
 * @property transformation identity of the transformation applied, null when none was needed (e.g. ITRF2014 output).
 * @property arrivalMonotonicMs when the host received the fix, on the host's monotonic clock (meaningful only within
 *   that clock domain and session); null = not recorded.
 */
public data class FixProvenance(
    val sourceDatum: io.github.pennstatecs.geokit.gnss.datum.FixDatum? = null,
    val outputDatum: io.github.pennstatecs.geokit.gnss.datum.FixDatum? = null,
    val coordinateEpochYear: Double? = null,
    val transformation: String? = null,
    val arrivalMonotonicMs: Long? = null,
    /** TCP reader generation within the owning source instance; null when unknown. */
    val connectionGeneration: Long? = null,
    /** Origin of individual measurements, null when not recorded. */
    val measurements: MeasurementProvenance? = null,
) {
    /** True once a datum normalisation recorded its source and output datum. */
    val normalized: Boolean get() = outputDatum != null
}

/** This fix with its host arrival time recorded (other provenance kept). */
public fun Fix.withArrival(monotonicMs: Long): Fix =
    copy(provenance = (provenance ?: FixProvenance()).copy(arrivalMonotonicMs = monotonicMs))
