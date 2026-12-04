package io.github.pennstatecs.geokit.ar.calibration

import kotlin.math.hypot
import kotlin.math.ln

/**
 * Advisory ranking of candidate control points by the geometric improvement they would bring to a registration.
 *
 * **Advisory only.** A candidate is an existing surveyed point with an *approximate* position in the source (model)
 * frame, typically obtained by mapping its surveyed coordinate through the current registration's inverse. Spatial
 * proximity does not establish a correspondence: nothing here pairs a control, and the operator must still identify the
 * matching model feature, after which the pair is subject to the usual validation. The ranking only answers "if a
 * correct correspondence were made here, how would the control geometry change?", using [ControlGeometryAssessment].
 *
 * Each candidate is evaluated independently as an additional fit control and, separately, judged as an independent
 * check. The ordering is lexicographic and explainable, in this priority:
 * 1. makes an unsolvable model solvable;
 * 2. reduces the number of critical controls (whose errors are invisible in residuals);
 * 3. improves relative conditioning (compared as a ratio), when it is below the criteria minimum;
 * 4. raises the lowest local redundancy, when it is below the criteria minimum;
 * 5. reduces the model-footprint prediction amplification, when it exceeds the criteria maximum;
 * then candidate id for determinism. Gains below 1 % are ignored. A candidate that fixes no current weakness is
 * suggested as an independent check (farthest from existing controls first) unless it is clustered with an existing
 * control, in which case it is reported as redundant. A clustered candidate is suggested as a fit control only when it
 * makes the model solvable, or when every formerly critical control reaches the minimum local redundancy.
 */
public object ControlCandidateAssistance {
    /** An existing surveyed point. [approximateSource] is its expected model-frame position; it is not a pairing. */
    public class Candidate(public val id: String, public val approximateSource: CalibrationPoint) {
        init { require(id.isNotBlank()) }
    }

    public enum class SuggestedRole { FIT, CHECK, NONE }

    public enum class Reason {
        MAKES_SOLVABLE, REMOVES_CRITICAL_CONTROL, IMPROVES_CONDITIONING, RAISES_LOWEST_REDUNDANCY,
        REDUCES_FOOTPRINT_AMPLIFICATION,
        /** No material fit improvement, but adds independent evidence (there are no checks yet, or it lies away
         * from existing controls). */
        INDEPENDENT_CHECK,
        /** Closer to an existing control than the clustering threshold: adds little geometry. */
        REDUNDANT_NEAR_EXISTING,
    }

    public class Suggestion internal constructor(
        public val id: String,
        public val role: SuggestedRole,
        reasons: List<Reason>,
        /** Distance from the approximate source to the nearest existing fit or check control, metres. */
        public val nearestExistingM: Double,
        public val conditioningBefore: Double?, public val conditioningAfter: Double?,
        public val lowestRedundancyBefore: Double?, public val lowestRedundancyAfter: Double?,
        public val footprintAmplificationBefore: Double?, public val footprintAmplificationAfter: Double?,
        public val criticalBefore: Int, public val criticalAfter: Int,
    ) {
        public val reasons: List<Reason> = java.util.Collections.unmodifiableList(ArrayList(reasons))
    }

    /** Relative gains below this (1 %) are treated as no material improvement. */
    private const val MATERIAL = 0.01

    /**
     * @param candidates at most 1000; ids must not overlap the fit or check ids. Candidates whose approximate source
     *   coincides with an existing control are reported as redundant.
     * @return one suggestion per candidate: FIT suggestions first in rank order, then CHECK, then NONE.
     */
    public fun rank(
        model: ControlGeometryAssessment.Model,
        fit: List<ControlPoint>,
        check: List<ControlPoint>,
        candidates: List<Candidate>,
        footprint: List<CalibrationPoint> = emptyList(),
        criteria: ControlGeometryAssessment.Criteria = ControlGeometryAssessment.Criteria(),
    ): List<Suggestion> {
        require(candidates.size <= 1000) { "Too many candidates" }
        val existingIds = (fit + check).map { it.id }.toSet()
        require(candidates.map { it.id }.toSet().size == candidates.size) { "Duplicate candidate ids" }
        require(candidates.none { it.id in existingIds }) { "Candidate is already a control" }
        if (candidates.isEmpty()) return emptyList()

        val before = if (fit.isEmpty()) null else ControlGeometryAssessment.assess(model, fit, check, footprint, criteria)
        val existing = (fit + check).map { it.source }
        var extent = 0.0
        for (i in existing.indices) for (j in i + 1 until existing.size) extent = maxOf(extent, distance(existing[i], existing[j]))

        fun critical(a: ControlGeometryAssessment.Assessment?) =
            a?.findings?.firstOrNull { it.type == ControlGeometryAssessment.FindingType.CRITICAL_CONTROL }?.ids?.size ?: 0
        fun lowest(a: ControlGeometryAssessment.Assessment?) = a?.influence?.mapNotNull { it.localRedundancy }?.minOrNull()

        class Scored(val s: Suggestion, val key: DoubleArray)
        val scored = candidates.map { c ->
            val point = ControlPoint(c.id, c.approximateSource, c.approximateSource)
            val after = ControlGeometryAssessment.assess(model, fit + point, check, footprint, criteria)
            val nearest = existing.minOfOrNull { distance(it, c.approximateSource) } ?: Double.POSITIVE_INFINITY
            val reasons = ArrayList<Reason>()
            val solvableGain = if ((before == null || !before.solvable) && after.solvable) 1.0 else 0.0
            if (solvableGain > 0) reasons += Reason.MAKES_SOLVABLE
            val criticalGain = if (after.solvable) (critical(before) - critical(after)).toDouble() else 0.0
            if (before?.solvable == true && criticalGain > 0) reasons += Reason.REMOVES_CRITICAL_CONTROL
            val cb = before?.relativeConditioning; val ca = after.relativeConditioning
            // Continuous gains count only when they address a current weakness under the caller's criteria.
            val conditioningGain = if (before?.solvable == true && cb != null && ca != null && cb > 0 && ca > 0 &&
                cb < criteria.minRelativeConditioning) ln(ca / cb) else 0.0
            if (conditioningGain > ln(1 + MATERIAL)) reasons += Reason.IMPROVES_CONDITIONING
            val rb = lowest(before); val ra = lowest(after)
            val redundancyGain = if (before?.solvable == true && rb != null && ra != null &&
                rb < criteria.minLocalRedundancy) ra - rb else 0.0
            if (redundancyGain > MATERIAL) reasons += Reason.RAISES_LOWEST_REDUNDANCY
            val fb = before?.maxFootprintAmplification; val fa = after.maxFootprintAmplification
            val footprintGain = if (fb != null && fa != null && fb > criteria.maxFootprintAmplification) ln(fb / fa) else 0.0
            if (footprintGain > ln(1 + MATERIAL)) reasons += Reason.REDUCES_FOOTPRINT_AMPLIFICATION

            val redundant = existing.isNotEmpty() && (nearest == 0.0 ||
                (extent > 0.0 && nearest < criteria.clusterFraction * extent))
            // A control next to an existing one is only worth fitting when it fixes identifiability, or when every
            // formerly critical control becomes adequately controlled (adding a neighbour to a critical control is the
            // redundancy remedy itself; a negligible baseline only makes the redundancy nonzero, not useful).
            val criticalIds = before?.findings?.firstOrNull {
                it.type == ControlGeometryAssessment.FindingType.CRITICAL_CONTROL }?.ids.orEmpty()
            val criticalResolvedWell = criticalIds.isNotEmpty() && criticalIds.all { id ->
                (after.influence.firstOrNull { it.id == id }?.localRedundancy ?: 0.0) >= criteria.minLocalRedundancy }
            if (redundant && solvableGain == 0.0 && !criticalResolvedWell) reasons.clear()
            val role = when {
                reasons.isNotEmpty() -> SuggestedRole.FIT
                redundant -> { reasons += Reason.REDUNDANT_NEAR_EXISTING; SuggestedRole.NONE }
                else -> { reasons += Reason.INDEPENDENT_CHECK; SuggestedRole.CHECK }
            }
            val suggestion = Suggestion(c.id, role, reasons, nearest, cb, ca, rb, ra, fb, fa, critical(before), critical(after))
            // Ignore immaterial continuous gains in the ordering so that noise cannot outrank real improvements.
            fun material(x: Double, t: Double) = if (x > t) x else 0.0
            Scored(suggestion, doubleArrayOf(solvableGain, criticalGain, material(conditioningGain, ln(1 + MATERIAL)),
                material(redundancyGain, MATERIAL), material(footprintGain, ln(1 + MATERIAL)),
                if (role == SuggestedRole.CHECK) nearest else 0.0))
        }
        val order = compareBy<Scored> { it.s.role.ordinal }
            .thenComparator { a, b ->
                for (k in a.key.indices) { val c = b.key[k].compareTo(a.key[k]); if (c != 0) return@thenComparator c }
                0
            }.thenBy { it.s.id }
        return scored.sortedWith(order).map { it.s }
    }

    private fun distance(a: CalibrationPoint, b: CalibrationPoint) =
        hypot(hypot(a.eastM - b.eastM, a.northM - b.northM), a.upM - b.upM)
}
