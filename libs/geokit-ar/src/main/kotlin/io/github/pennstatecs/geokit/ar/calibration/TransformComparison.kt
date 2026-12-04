package io.github.pennstatecs.geokit.ar.calibration

import io.github.pennstatecs.geokit.heading.HeadingMath

import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.sqrt

/**
 * A source-to-target registration transform of any supported kind, viewed as target = s·R·source + t
 * (row-major proper R, uniform s > 0). Construct with [of]. Both transforms compared must map the same source frame
 * to the same target frame; [TransformComparison] cannot check that, the caller must.
 */
public class ComparableTransform private constructor(
    internal val scale: Double,
    rotation: DoubleArray,
    private val map: (CalibrationPoint) -> CalibrationPoint,
    /** Clockwise heading in degrees when the transform is a heading-only [HeadingTransform]; null otherwise. */
    public val headingDeg: Double?,
) {
    internal val r: DoubleArray = rotation.copyOf()
    internal fun apply(p: CalibrationPoint): CalibrationPoint = map(p)

    public companion object {
        public fun of(t: HeadingTransform): ComparableTransform {
            val a = Math.toRadians(t.headingDeg % 360.0)
            val c = kotlin.math.cos(a); val s = kotlin.math.sin(a)
            // HeadingTransform: east' = c·e + s·n, north' = −s·e + c·n.
            return ComparableTransform(1.0, doubleArrayOf(c, s, 0.0, -s, c, 0.0, 0.0, 0.0, 1.0), t::apply, t.headingDeg)
        }
        public fun of(t: RigidTransform3D): ComparableTransform = ComparableTransform(1.0, t.rotation(), t::apply, null)
        public fun of(t: SimilarityTransform3D): ComparableTransform =
            ComparableTransform(t.scale, t.rotation(), t::apply, null)
    }
}

/**
 * Read-only comparison of two registration transforms through their relative transform B∘A⁻¹ and through the
 * displacement of the same source points. Angles are never compared by subtracting Euler angles:
 * the relative rotation R_B R_Aᵀ gives a geodesic angle in [0°, 180°] that is independent of rotation conventions.
 *
 * The displacements b(x) − a(x) are in target-frame metres. They answer "how far does the same model point move between
 * these two registrations", which is the physically meaningful difference; rotation and translation components alone
 * depend on the choice of origin. Nothing here judges which registration is better or restores either.
 */
public object TransformComparison {
    public class Difference internal constructor(
        /** Geodesic angle of the relative rotation R_B R_Aᵀ, degrees in [0, 180]. */
        public val rotationAngleDeg: Double,
        axis: DoubleArray?,
        /** s_B / s_A. */
        public val scaleRatio: Double,
        /** Signed B − A clockwise heading difference wrapped to (−180, 180], only when both are heading transforms. */
        public val headingDifferenceDeg: Double?,
        displacements: List<CalibrationPoint>,
        public val rmsDisplacementM: Double,
        public val maxDisplacementM: Double,
        /** Index into the compared points of the largest displacement. */
        public val maxDisplacementIndex: Int,
    ) {
        private val unitAxis = axis?.copyOf()
        /** Unit axis of the relative rotation in the target frame (right-hand rule), or null for no rotation. */
        public fun rotationAxis(): DoubleArray? = unitAxis?.copyOf()
        /** (s_B / s_A − 1) · 10⁶. */
        public val scaleDifferencePpm: Double get() = (scaleRatio - 1.0) * 1e6
        /** b(xᵢ) − a(xᵢ) for each compared point, target metres. */
        public val displacements: List<CalibrationPoint> =
            java.util.Collections.unmodifiableList(ArrayList(displacements))
    }

    /**
     * @param points source-frame points at which to compare (for example model footprint vertices or the fit sources).
     *   At least one is required; the rotation and scale results do not depend on them.
     */
    public fun compare(a: ComparableTransform, b: ComparableTransform, points: List<CalibrationPoint>): Difference {
        require(points.isNotEmpty()) { "At least one comparison point is required" }
        val rel = DoubleArray(9) { k -> (0..2).sumOf { b.r[(k / 3) * 3 + it] * a.r[(k % 3) * 3 + it] } }
        // vee(R − Rᵀ) = 2 sinθ · axis; trace = 1 + 2 cosθ. atan2 keeps accuracy near 0 and near 180°.
        val v = doubleArrayOf(rel[7] - rel[5], rel[2] - rel[6], rel[3] - rel[1])
        val sin2 = hypot(hypot(v[0], v[1]), v[2])
        val cos2 = rel[0] + rel[4] + rel[8] - 1.0
        val angle = atan2(sin2, cos2)
        val axis: DoubleArray? = when {
            angle == 0.0 -> null
            // Near a half turn sinθ loses relative accuracy; R + I = 2 u uᵀ there, so take its largest column.
            sin2 < 1e-6 && cos2 < 0.0 -> {
                val m = DoubleArray(9) { rel[it] + if (it % 4 == 0) 1.0 else 0.0 }
                // Diagonal of R + I is 2uₖ² (plus O(sin²θ)): the largest picks a column with a well-scaled component.
                val col = (0..2).maxBy { m[it * 3 + it] }
                val u = DoubleArray(3) { m[it * 3 + col] }
                val n = hypot(hypot(u[0], u[1]), u[2])
                // Fix the sign with the residual sine direction when it is available.
                val sign = if (u[0] * v[0] + u[1] * v[1] + u[2] * v[2] < 0) -1.0 else 1.0
                if (n > 0) DoubleArray(3) { sign * u[it] / n } else null
            }
            else -> DoubleArray(3) { v[it] / sin2 }
        }
        val heading = if (a.headingDeg != null && b.headingDeg != null) wrap(b.headingDeg - a.headingDeg) else null
        val displacements = points.map { p ->
            val x = a.apply(p); val y = b.apply(p)
            CalibrationPoint(y.eastM - x.eastM, y.northM - x.northM, y.upM - x.upM)
        }
        val norms = displacements.map { hypot(hypot(it.eastM, it.northM), it.upM) }
        val maxIndex = norms.indices.maxBy { norms[it] }
        val rms = norms.fold(0.0) { h, d -> hypot(h, d) } / sqrt(norms.size.toDouble())
        require(rms.isFinite()) { "Displacement overflow" }
        return Difference(Math.toDegrees(angle), axis, b.scale / a.scale, heading, displacements, rms,
            norms[maxIndex], maxIndex)
    }

    /** Signed angle difference wrapped to (−180, 180] degrees ([HeadingMath.normalize180]). */
    public fun wrap(deg: Double): Double {
        require(deg.isFinite())
        return HeadingMath.normalize180(deg)
    }
}
