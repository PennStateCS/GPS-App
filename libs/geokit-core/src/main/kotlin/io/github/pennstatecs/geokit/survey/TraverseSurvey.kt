package io.github.pennstatecs.geokit.survey

import kotlin.math.*

/** Cartesian horizontal survey position in metres, within a single fixed grid or local frame. */
public class SurveyPoint2D(public val eastM: Double, public val northM: Double) {
    init { require(eastM.isFinite() && northM.isFinite()) }
}

/** Measured horizontal distance and clockwise bearing from grid north, in metres and degrees.
 * Caller must reduce slope distances and reconcile true/grid/magnetic bearings before use.
 */
public class TraverseLeg(public val distanceM: Double, public val bearingDeg: Double) {
    init { require(distanceM.isFinite() && distanceM > 0 && bearingDeg.isFinite()) }
    public val deltaEastM: Double get() = distanceM * sin(Math.toRadians(bearingDeg % 360))
    public val deltaNorthM: Double get() = distanceM * cos(Math.toRadians(bearingDeg % 360))
}

/** Observed minus expected endpoint displacement. Relative precision is total length / misclosure;
 * null for exact closure, rather than an infinite numeric value. No accuracy certification.
 */
public class TraverseClosure internal constructor(
    public val eastMisclosureM: Double, public val northMisclosureM: Double,
    public val totalLengthM: Double
) {
    public val linearMisclosureM: Double get() = hypot(eastMisclosureM, northMisclosureM)
    /** N of the 1:N precision ratio; null when the traverse closes exactly or the ratio is not finite (subnormal misclosure). */
    public val relativePrecision: Double? get() = if (linearMisclosureM == 0.0) null else
        (totalLengthM / linearMisclosureM).takeIf { it.isFinite() }
}

/** Compass (Bowditch) or transit correction. Neither is a rigorous least-squares network adjustment. */
public enum class TraverseAdjustmentMethod { BOWDITCH, TRANSIT }

/** Adjusted displacement and correction of one observed leg. */
public class AdjustedTraverseLeg internal constructor(
    public val observed: TraverseLeg, public val eastCorrectionM: Double,
    public val northCorrectionM: Double, public val endpoint: SurveyPoint2D
) {
    public val adjustedEastM: Double get() = observed.deltaEastM + eastCorrectionM
    public val adjustedNorthM: Double get() = observed.deltaNorthM + northCorrectionM
}

/** Original closure and adjusted leg sequence, including the cumulative endpoints. */
public class TraverseAdjustment internal constructor(
    public val closure: TraverseClosure, public val method: TraverseAdjustmentMethod,
    legs: List<AdjustedTraverseLeg>
) {
    public val legs: List<AdjustedTraverseLeg> = java.util.Collections.unmodifiableList(ArrayList(legs))
}

/** Traditional plane traverse calculations in metres, in one planar frame (convert survey feet first).
 * Start and end can be the same point (closed loop) or different known controls (link traverse).
 * Angular closure and adjustment are separate from these linear closure operations.
 */
public object TraverseSurvey {
    public fun closure(start: SurveyPoint2D, end: SurveyPoint2D, legs: List<TraverseLeg>): TraverseClosure {
        require(legs.isNotEmpty())
        val e = legs.sumOf { it.deltaEastM } - (end.eastM - start.eastM)
        val n = legs.sumOf { it.deltaNorthM } - (end.northM - start.northM)
        val length = legs.sumOf { it.distanceM }
        require(listOf(e,n,length,hypot(e,n)).all(Double::isFinite)) { "Traverse arithmetic overflow" }
        return TraverseClosure(e,n,length)
    }

    /** Bowditch allocates both corrections by leg length. Transit allocates the east and north
     * corrections by absolute observed component respectively. An axis with no measurable
     * component cannot absorb a nonzero misclosure under the transit rule.
     */
    public fun adjust(start: SurveyPoint2D, end: SurveyPoint2D, legs: List<TraverseLeg>,
        method: TraverseAdjustmentMethod): TraverseAdjustment {
        val c = closure(start,end,legs)
        val eTotal = if(method == TraverseAdjustmentMethod.BOWDITCH) c.totalLengthM else legs.sumOf { abs(it.deltaEastM) }
        val nTotal = if(method == TraverseAdjustmentMethod.BOWDITCH) c.totalLengthM else legs.sumOf { abs(it.deltaNorthM) }
        require(eTotal.isFinite() && nTotal.isFinite())
        // Treat numerical remnants of cardinal bearings as zero for an effectively absent axis.
        fun correction(error: Double, component: Double, denominator: Double): Double {
            if (method == TraverseAdjustmentMethod.TRANSIT && denominator <= c.totalLengthM * 1e-14) {
                require(abs(error) <= c.totalLengthM * 1e-14) { "Transit adjustment has no component on the misclosed axis" }
                return 0.0
            }
            return -error * (component / denominator)
        }
        var e = start.eastM
        var n = start.northM
        val adjusted = legs.map { leg ->
            val ce = correction(c.eastMisclosureM, if(method == TraverseAdjustmentMethod.BOWDITCH) leg.distanceM else abs(leg.deltaEastM),eTotal)
            val cn = correction(c.northMisclosureM, if(method == TraverseAdjustmentMethod.BOWDITCH) leg.distanceM else abs(leg.deltaNorthM),nTotal)
            e += leg.deltaEastM + ce
            n += leg.deltaNorthM + cn
            AdjustedTraverseLeg(leg,ce,cn,SurveyPoint2D(e,n))
        }
        return TraverseAdjustment(c,method,adjusted)
    }

    /** Signed interior-angle misclosure of a simple closed planar polygon, degrees.
     * Angles must already be consistently measured interior angles (including reflex angles).
     */
    public fun angularMisclosureDeg(interiorAnglesDeg: DoubleArray): Double {
        require(interiorAnglesDeg.size >= 3 && interiorAnglesDeg.all { it.isFinite() && it > 0 && it < 360 })
        return interiorAnglesDeg.sum() - (interiorAnglesDeg.size - 2.0)*180
    }

    /** Equal-weight angular adjustment of a closed planar polygon. No bearing computation. */
    public fun adjustInteriorAngles(interiorAnglesDeg: DoubleArray): DoubleArray {
        val correction = -angularMisclosureDeg(interiorAnglesDeg) / interiorAnglesDeg.size
        return DoubleArray(interiorAnglesDeg.size) { interiorAnglesDeg[it] + correction }.also {
            require(it.all { a -> a > 0 && a < 360 }) { "Adjusted angle outside interior angle range" }
        }
    }
}
