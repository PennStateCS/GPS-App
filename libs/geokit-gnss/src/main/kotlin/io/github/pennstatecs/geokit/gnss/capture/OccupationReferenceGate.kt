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
 * - NOT_APPLICABLE: the receiver cannot compensate, so the epoch uses the antenna reduction: it belongs to the
 *   **antenna** group (binds it, and is compatible with antenna epochs). After epochs were averaged, a change between
 *   NOT_APPLICABLE / antenna and the pole tip, in either direction, stops ([StopReason.REFERENCE_CHANGED]).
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
 * age, solution type) may still reject the epoch. Each accepted epoch gets an [Admission] token ([lastAdmission]);
 * when the session actually averages that epoch, call [commit] with its token — the provenance ([uncertainAveraged],
 * [averagedByReference]) comes only from committed epochs. A token commits at most once, only until the next
 * [decide], and never after a stop. [bound] can only change before anything was averaged.
 *
 * A [Decision.Stop] is terminal: every later [decide] returns the same stop ([stoppedBy]) and nothing commits.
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

    /** Proof that [decide] accepted one epoch; commit it once if the session averages that epoch. */
    public class Admission internal constructor(internal val evidence: ReferenceEvidence) {
        /** The evidence the epoch was accepted with. */
        public val reference: EpochReference get() = evidence.reference
    }

    public sealed interface Decision {
        public data object Accept : Decision
        public data class Exclude(val why: String) : Decision
        public data class Stop(val reason: StopReason, val detail: String) : Decision
    }

    /** The group the occupation is bound to: [EpochReference.ANTENNA] or [EpochReference.POLE_TIP]; null = none yet. */
    public var bound: EpochReference? = null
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

    /** The token of the epoch [decide] accepted last, until the next [decide] or its [commit]; null otherwise. */
    public var lastAdmission: Admission? = null
        private set

    /** The terminal stop, once [decide] returned one; null while the occupation may continue. */
    public var stoppedBy: Decision.Stop? = null
        private set

    /**
     * Records that the session averaged the epoch [admission] was issued for. Returns false (and records nothing) for a
     * token that is not the current one — already committed, superseded by a later [decide], from another gate — or
     * after a stop.
     */
    public fun commit(admission: Admission): Boolean {
        if (stoppedBy != null || admission !== lastAdmission) return false
        lastAdmission = null
        val r = admission.evidence.reference
        averagedCounts[r] = (averagedCounts[r] ?: 0) + 1
        if (r == EpochReference.ANTENNA_UNCERTAIN) uncertainAveraged = true
        return true
    }

    /**
     * @param averaged epochs the occupation has already averaged (the session's accepted count).
     * @param nowMs monotonic time (ms), for the no-valid-epochs timeout.
     */
    public fun decide(e: ReferenceEvidence, averaged: Int, nowMs: Long): Decision {
        stoppedBy?.let { return it }
        lastAdmission = null
        val d = evaluate(e, averaged, nowMs)
        when (d) {
            Decision.Accept -> lastAdmission = Admission(e)
            is Decision.Stop -> stoppedBy = d
            is Decision.Exclude -> Unit
        }
        return d
    }

    private fun evaluate(e: ReferenceEvidence, averaged: Int, nowMs: Long): Decision {
        val occupied = averaged > 0
        val group = when (e.reference) {
            EpochReference.NOT_APPLICABLE, EpochReference.ANTENNA, EpochReference.ANTENNA_UNCERTAIN -> EpochReference.ANTENNA
            EpochReference.POLE_TIP -> EpochReference.POLE_TIP
            EpochReference.MAY_BE_COMPENSATED -> null
        }
        if (group == null) return mayBeCompensated(e, occupied, nowMs)
        if (occupied && bound != null && bound != group) {
            val from = label(bound)
            val to = if (e.reference == EpochReference.NOT_APPLICABLE) "not applicable (no tilt reference)" else label(group)
            return Decision.Stop(StopReason.REFERENCE_CHANGED, "$from → $to")
        }
        // An epoch averaged before any binding existed can only have been antenna-group (NOT_APPLICABLE is antenna now),
        // but a caller may pass averaged > 0 with no binding (e.g. a gate created mid-occupation): never bind the pole
        // tip onto epochs of unknown reference.
        if (occupied && bound == null && group == EpochReference.POLE_TIP) {
            return Decision.Stop(StopReason.REFERENCE_CHANGED, "unbound averaged epochs → pole tip")
        }
        bound = group
        if (group == EpochReference.POLE_TIP && e.receiverWarning) {
            return suspend(exclude("receiver tilt warning", nowMs, countsAsUnadmitted = false), nowMs, warning = true)
        }
        firstUnadmittedMs = null
        suspendedSinceMs = null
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
