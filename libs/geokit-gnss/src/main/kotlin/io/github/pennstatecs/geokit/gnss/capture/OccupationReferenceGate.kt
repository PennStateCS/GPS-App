package io.github.pennstatecs.geokit.gnss.capture

/**
 * Which physical point one epoch's position refers to, as far as the receiver's evidence allows. Receiver-neutral:
 * a vendor module (e.g. geokit-receiver-emlid's position-reference rules) maps its own evidence onto it.
 */
public enum class EpochReference {
    /** The antenna (not tilt-compensated): the caller applies its pole-height / phase-centre reduction. */
    ANTENNA,
    /** Not established, but nothing suggests a compensated position: treated as the antenna, flagged as uncertain. */
    ANTENNA_UNCERTAIN,
    /** The receiver already moved the position to the pole tip: the caller must NOT reduce it again. */
    POLE_TIP,
    /** May already be the pole tip: never reduced, never averaged. */
    MAY_BE_COMPENSATED,
    /** The receiver cannot compensate tilt (and shows no sign of it): no reference rules apply. */
    NOT_APPLICABLE,
}

/**
 * One epoch's reference and the evidence behind it, in receiver-neutral terms.
 *
 * @property tiltMatched the epoch was paired with the receiver's own tilt-state message for that epoch.
 * @property tiltStreamStale the tilt-state stream had gone stale at this epoch.
 * @property firmwareUnconfirmed the receiver firmware is unknown or too old to confirm compensated output.
 * @property receiverWarning the matched tilt state carries a receiver warning (compensation degraded).
 * @property reason vendor reason for diagnostics details (free text, never interpreted).
 */
public data class ReferenceEvidence(
    val reference: EpochReference,
    val tiltMatched: Boolean = false,
    val tiltStreamStale: Boolean = false,
    val firmwareUnconfirmed: Boolean = false,
    val receiverWarning: Boolean = false,
    val reason: String? = null,
    val matchDetail: String? = null,
)

/**
 * Keeps one surveying occupation to one position reference: antenna epochs ([EpochReference.ANTENNA] /
 * [EpochReference.ANTENNA_UNCERTAIN]) and pole-tip epochs ([EpochReference.POLE_TIP]) are never averaged together.
 * Pure and single-threaded (call [decide] in epoch order); it never changes a position, it only admits, excludes or
 * stops. Composes in front of [ObservationSession] like [HeightAdmission].
 *
 * Per epoch:
 * - NOT_APPLICABLE: admitted, no binding — except in an occupation already bound to the pole tip with epochs
 *   averaged: a receiver / profile change to one without tilt would mix antenna-reduced epochs into a pole-tip average,
 *   so it stops ([StopReason.REFERENCE_CHANGED]). (NOT_APPLICABLE epochs use the antenna reduction, so they are
 *   compatible with an antenna occupation.)
 * - Antenna / pole tip before anything was averaged: (re)binds to that group and is admitted (a pole-tip epoch with a
 *   receiver warning is excluded: degraded compensation is never averaged).
 * - The *other* group once epochs were averaged: [Decision.Stop] ([StopReason.REFERENCE_CHANGED]).
 * - MAY_BE_COMPENSATED: never admitted.
 *   - Pole-tip occupation: firmware unconfirmed → stop ([StopReason.FIRMWARE_UNKNOWN]); a matched tilt state or a
 *     stale tilt stream (compensation lost) → stop ([StopReason.TILT_LOST]); a single unmatched epoch is excluded.
 *   - Antenna occupation: a matched tilt state that now makes the position possibly compensated → stop
 *     ([StopReason.REFERENCE_CHANGED]); unmatched → excluded.
 *   - Before anything was averaged: excluded; when nothing admissible arrived for [noValidEpochsMs] while such epochs
 *     keep arriving → stop ([StopReason.MAY_BE_COMPENSATED]).
 * - Suspension: once epochs were averaged, every excluded epoch suspends averaging. A single late or dropped tilt
 *   message is tolerated, but when nothing admissible arrived for [referenceLossMs] the occupation stops
 *   ([StopReason.REFERENCE_UNCERTAIN], or [StopReason.RECEIVER_WARNING] when the receiver's warning is the cause). A
 *   pole-tip epoch with a receiver warning also counts towards [referenceLossMs] before anything was averaged. An
 *   admitted epoch of the bound group resets the timer.
 *
 * Accept vs averaged: [decide] answers for the reference rules only; other filters (height, freshness, correction
 * age, solution type) may still reject the epoch. Call [commit] for each epoch the session actually averaged — the
 * provenance ([uncertainAveraged]) comes only from those. [bound] can only change before anything was averaged.
 *
 * Time is the caller's monotonic clock (ms).
 *
 * @param noValidEpochsMs how long possibly-compensated epochs may arrive, with nothing admitted and nothing averaged,
 *   before stopping.
 * @param referenceLossMs how long averaging may stay suspended (excluded epochs only) before stopping.
 */
public class OccupationReferenceGate(
    private val noValidEpochsMs: Long,
    private val referenceLossMs: Long = noValidEpochsMs,
) {

    /** Why the occupation was stopped; [code] is a stable diagnostics token. */
    public enum class StopReason(public val code: String) {
        REFERENCE_CHANGED("position_reference_changed"),
        TILT_LOST("tilt_state_lost"),
        MAY_BE_COMPENSATED("may_be_compensated"),
        FIRMWARE_UNKNOWN("firmware_unknown"),
        /** Averaging stayed suspended for [referenceLossMs]: the reference could not be confirmed any more. */
        REFERENCE_UNCERTAIN("reference_uncertain"),
        /** The receiver kept reporting a compensation warning for [referenceLossMs]. */
        RECEIVER_WARNING("receiver_warning_persistent"),
    }

    public sealed interface Decision {
        public data object Accept : Decision
        public data class Exclude(val why: String) : Decision
        public data class Stop(val reason: StopReason, val detail: String) : Decision
    }

    /** The group the occupation is bound to: [EpochReference.ANTENNA] or [EpochReference.POLE_TIP]; null = none yet. */
    public var bound: EpochReference? = null
        private set

    /** True when an [EpochReference.ANTENNA_UNCERTAIN] epoch passed [decide] (not necessarily averaged). */
    @Deprecated("Gate acceptance does not mean the epoch was averaged; use uncertainAveraged.", ReplaceWith("uncertainAveraged"))
    public var uncertainAdmitted: Boolean = false
        private set

    /** True when an averaged epoch ([commit]) was [EpochReference.ANTENNA_UNCERTAIN]: the saved result is uncertain. */
    public var uncertainAveraged: Boolean = false
        private set

    /** Epochs averaged ([commit]) per reference. */
    public val averagedByReference: Map<EpochReference, Int> get() = averagedCounts.toMap()
    private val averagedCounts = HashMap<EpochReference, Int>()

    /** Epochs excluded so far. */
    public var excluded: Int = 0
        private set

    private var firstUnadmittedMs: Long? = null
    private var suspendedSinceMs: Long? = null

    /** Records that the session averaged an epoch whose evidence was [e] (after [decide] accepted it). */
    public fun commit(e: ReferenceEvidence) {
        averagedCounts[e.reference] = (averagedCounts[e.reference] ?: 0) + 1
        if (e.reference == EpochReference.ANTENNA_UNCERTAIN) uncertainAveraged = true
    }

    /**
     * @param averaged epochs the occupation has already averaged (the session's accepted count).
     * @param nowMs monotonic time (ms), for the no-valid-epochs timeout.
     */
    public fun decide(e: ReferenceEvidence, averaged: Int, nowMs: Long): Decision {
        val occupied = averaged > 0
        val group = when (e.reference) {
            EpochReference.NOT_APPLICABLE -> return if (occupied && bound == EpochReference.POLE_TIP)
                Decision.Stop(StopReason.REFERENCE_CHANGED, "pole tip → not applicable (no tilt reference)")
            else Decision.Accept
            EpochReference.ANTENNA, EpochReference.ANTENNA_UNCERTAIN -> EpochReference.ANTENNA
            EpochReference.POLE_TIP -> EpochReference.POLE_TIP
            EpochReference.MAY_BE_COMPENSATED -> null
        }
        if (group == null) return mayBeCompensated(e, occupied, nowMs)
        if (occupied && bound != null && bound != group) {
            return Decision.Stop(StopReason.REFERENCE_CHANGED, "${label(bound)} → ${label(group)}")
        }
        bound = group
        if (group == EpochReference.POLE_TIP && e.receiverWarning) {
            return suspend(exclude("receiver tilt warning", nowMs, countsAsUnadmitted = false), nowMs, warning = true)
        }
        firstUnadmittedMs = null
        suspendedSinceMs = null
        @Suppress("DEPRECATION")
        if (e.reference == EpochReference.ANTENNA_UNCERTAIN) uncertainAdmitted = true
        return Decision.Accept
    }

    private fun mayBeCompensated(e: ReferenceEvidence, occupied: Boolean, nowMs: Long): Decision {
        val match = e.matchDetail ?: "none"
        if (occupied) {
            when (bound) {
                EpochReference.POLE_TIP -> when {
                    e.firmwareUnconfirmed ->
                        return Decision.Stop(StopReason.FIRMWARE_UNKNOWN, "firmware unconfirmed (${e.reason}) match=$match")
                    e.tiltMatched || e.tiltStreamStale ->
                        return Decision.Stop(StopReason.TILT_LOST, "${e.reason ?: "unknown"} match=$match")
                }
                EpochReference.ANTENNA -> if (e.tiltMatched) {
                    return Decision.Stop(StopReason.REFERENCE_CHANGED, "antenna → may be compensated (${e.reason})")
                }
                else -> Unit
            }
            return suspend(exclude("may be compensated ($match)", nowMs, countsAsUnadmitted = false), nowMs, warning = false)
        }
        val d = exclude("may be compensated ($match)", nowMs, countsAsUnadmitted = true)
        val since = firstUnadmittedMs
        return if (since != null && nowMs - since >= noValidEpochsMs) {
            Decision.Stop(StopReason.MAY_BE_COMPENSATED, "${e.reason} for ${nowMs - since} ms")
        } else d
    }

    /** An excluded epoch suspends averaging; stops once suspended for [referenceLossMs]. */
    private fun suspend(d: Decision, nowMs: Long, warning: Boolean): Decision {
        val since = suspendedSinceMs ?: nowMs.also { suspendedSinceMs = it }
        if (nowMs - since < referenceLossMs) return d
        return if (warning) Decision.Stop(StopReason.RECEIVER_WARNING, "receiver tilt warning for ${nowMs - since} ms")
        else Decision.Stop(StopReason.REFERENCE_UNCERTAIN, "no confirmed reference for ${nowMs - since} ms (${(d as? Decision.Exclude)?.why})")
    }

    private fun exclude(why: String, nowMs: Long, countsAsUnadmitted: Boolean): Decision {
        excluded++
        if (countsAsUnadmitted && firstUnadmittedMs == null) firstUnadmittedMs = nowMs
        return Decision.Exclude(why)
    }

    private fun label(r: EpochReference?) = when (r) {
        EpochReference.POLE_TIP -> "pole tip"
        EpochReference.ANTENNA -> "antenna"
        else -> "none"
    }
}
