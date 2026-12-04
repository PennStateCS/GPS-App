package io.github.pennstatecs.geokit.geometry

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * A Cartesian 3-vector in double precision. Units and frame are the caller's (normally metres in a right-handed
 * frame such as local ENU). Components must be finite.
 */
public data class Vector3(public val x: Double, public val y: Double, public val z: Double) {
    init { require(x.isFinite() && y.isFinite() && z.isFinite()) { "Vector components must be finite" } }

    public operator fun plus(o: Vector3): Vector3 = Vector3(x + o.x, y + o.y, z + o.z)
    public operator fun minus(o: Vector3): Vector3 = Vector3(x - o.x, y - o.y, z - o.z)
    public operator fun times(s: Double): Vector3 = Vector3(x * s, y * s, z * s)
    public operator fun unaryMinus(): Vector3 = Vector3(-x, -y, -z)
    public infix fun dot(o: Vector3): Double = x * o.x + y * o.y + z * o.z
    public infix fun cross(o: Vector3): Vector3 = Vector3(y * o.z - z * o.y, z * o.x - x * o.z, x * o.y - y * o.x)

    /** Euclidean length without intermediate overflow or underflow. */
    public val norm: Double get() = hypot(hypot(x, y), z)

    /** Unit vector in the same direction; rejects the zero vector. */
    public fun unit(): Vector3 {
        val n = norm
        require(n > 0.0) { "Zero vector has no direction" }
        return Vector3(x / n, y / n, z / n)
    }

    public companion object {
        public val ZERO: Vector3 = Vector3(0.0, 0.0, 0.0)
        public val X: Vector3 = Vector3(1.0, 0.0, 0.0)
        public val Y: Vector3 = Vector3(0.0, 1.0, 0.0)
        public val Z: Vector3 = Vector3(0.0, 0.0, 1.0)
    }
}

/** Coordinate axis of a right-handed frame. */
public enum class Axis(internal val index: Int) { X(0), Y(1), Z(2) }

/**
 * Tait–Bryan angle sequence. [first], [second] and [third] are distinct axes.
 *
 * - **Intrinsic** (rotating axes, e.g. yaw–pitch–roll as Z–Y′–X″): the rotation is
 *   R = R_first(a₁) · R_second(a₂) · R_third(a₃).
 * - **Extrinsic** (fixed axes): rotate about fixed [first] by a₁, then fixed [second] by a₂, then fixed [third] by a₃,
 *   so R = R_third(a₃) · R_second(a₂) · R_first(a₁). Extrinsic X–Y–Z equals intrinsic Z–Y′–X″ with reversed angles.
 *
 * All elementary rotations are active and right-handed: positive angles turn counter-clockwise when looking from the
 * positive axis toward the origin.
 */
public class EulerSequence(public val first: Axis, public val second: Axis, public val third: Axis, public val intrinsic: Boolean) {
    init { require(first != second && second != third && first != third) { "Only Tait–Bryan sequences are supported" } }
    override fun toString(): String = (if (intrinsic) "intrinsic " else "extrinsic ") + "$first$second$third"

    public companion object {
        /** Intrinsic Z–Y′–X″ (yaw, pitch, roll), the usual aerospace convention for a z-up frame. */
        public val YAW_PITCH_ROLL: EulerSequence = EulerSequence(Axis.Z, Axis.Y, Axis.X, intrinsic = true)
    }
}

/**
 * Euler angles in radians for an [EulerSequence]. When the second angle is ±90° (gimbal lock) the first and third
 * angles are not separately determined; [gimbalLock] is then true and the angle applied first to a vector is set to
 * zero ([third] for an intrinsic sequence, [first] for an extrinsic one). The rotation itself is still reproduced.
 */
public class EulerAngles internal constructor(
    public val first: Double, public val second: Double, public val third: Double, public val gimbalLock: Boolean,
)

/**
 * A proper rotation (orthonormal, determinant +1) of a right-handed 3D frame, stored as a unit quaternion with
 * non-negative scalar part. Rotations are **active**: [apply] turns a vector within one frame. To express a fixed
 * vector in a rotated frame (a passive change of basis), apply the [inverse].
 *
 * Matrices are 3×3 and multiply column vectors (v′ = R·v). [matrixRowMajor] lists R row by row; [matrixColumnMajor]
 * lists it column by column (OpenGL/ARCore layout). Composition reads right to left like matrices:
 * `(a * b).apply(v) == a.apply(b.apply(v))`.
 */
public class Rotation3 private constructor(w: Double, x: Double, y: Double, z: Double) {
    public val w: Double; public val x: Double; public val y: Double; public val z: Double
    init {
        val n = sqrt(w * w + x * x + y * y + z * z)
        require(n.isFinite() && n > 0.0) { "Quaternion must be finite and nonzero" }
        val s = if (w < 0.0) -1.0 / n else 1.0 / n
        this.w = w * s; this.x = x * s; this.y = y * s; this.z = z * s
    }

    // Initializers see the constructor parameters (unnormalized) under the same names: read the properties explicitly.
    private val m: DoubleArray by lazy {
        val w = this.w; val x = this.x; val y = this.y; val z = this.z
        val xx = x * x; val yy = y * y; val zz = z * z
        val xy = x * y; val xz = x * z; val yz = y * z; val wx = w * x; val wy = w * y; val wz = w * z
        doubleArrayOf(
            1 - 2 * (yy + zz), 2 * (xy - wz), 2 * (xz + wy),
            2 * (xy + wz), 1 - 2 * (xx + zz), 2 * (yz - wx),
            2 * (xz - wy), 2 * (yz + wx), 1 - 2 * (xx + yy),
        )
    }

    /** R·v. */
    public fun apply(v: Vector3): Vector3 = Vector3(
        m[0] * v.x + m[1] * v.y + m[2] * v.z,
        m[3] * v.x + m[4] * v.y + m[5] * v.z,
        m[6] * v.x + m[7] * v.y + m[8] * v.z,
    )

    public fun inverse(): Rotation3 = Rotation3(w, -x, -y, -z)

    /** Composition: apply [other] first, then this. */
    public operator fun times(other: Rotation3): Rotation3 = Rotation3(
        w * other.w - x * other.x - y * other.y - z * other.z,
        w * other.x + x * other.w + y * other.z - z * other.y,
        w * other.y - x * other.z + y * other.w + z * other.x,
        w * other.z + x * other.y - y * other.x + z * other.w,
    )

    public fun matrixRowMajor(): DoubleArray = m.copyOf()
    public fun matrixColumnMajor(): DoubleArray = DoubleArray(9) { m[(it % 3) * 3 + it / 3] }

    /** Rotation angle in radians, in [0, π], computed as 2·atan2(|v|, w), which stays accurate near 0 and near π. */
    public val angle: Double get() = 2 * atan2(sqrt(x * x + y * y + z * z), w)

    /** Unit rotation axis, or null for the identity (no defined axis). */
    public fun axis(): Vector3? {
        val s = sqrt(x * x + y * y + z * z)
        return if (s == 0.0) null else Vector3(x / s, y / s, z / s)
    }

    /** Rotation vector (axis × angle, radians); zero for the identity. Unique up to the sign choice at exactly π. */
    public fun rotationVector(): Vector3 {
        val s = sqrt(x * x + y * y + z * z)
        if (s == 0.0) return Vector3.ZERO
        val k = angle / s
        return Vector3(x * k, y * k, z * k)
    }

    /** Geodesic angular distance to [other] in radians, in [0, π]: the angle of this⁻¹·other. */
    public fun angleTo(other: Rotation3): Double {
        // |⟨q1, q2⟩| = cos(θ/2); use the sign-insensitive form via the relative rotation for accuracy near 0.
        return (inverse() * other).angle
    }

    /**
     * Spherical linear interpolation along the shortest geodesic: t = 0 gives this, t = 1 gives [other]. Uses the
     * relative rotation's rotation vector, which is accurate for very small and for near-π differences. At exactly
     * π apart the path direction is one of the two equivalent shortest paths.
     */
    public fun slerp(other: Rotation3, t: Double): Rotation3 {
        require(t.isFinite()) { "Interpolation parameter must be finite" }
        val delta = (inverse() * other).rotationVector()
        return this * fromRotationVector(delta * t)
    }

    /** Euler angles for [sequence] (radians). See [EulerAngles] for gimbal lock. */
    public fun toEuler(sequence: EulerSequence): EulerAngles {
        if (!sequence.intrinsic) {
            // Extrinsic (i, j, k) with angles (a1, a2, a3) is intrinsic (k, j, i) with angles (a3, a2, a1).
            val e = toEuler(EulerSequence(sequence.third, sequence.second, sequence.first, intrinsic = true))
            return EulerAngles(e.third, e.second, e.first, e.gimbalLock)
        }
        val i = sequence.first.index; val j = sequence.second.index; val k = sequence.third.index
        val s = if ((j - i + 3) % 3 == 1) 1.0 else -1.0  // +1 for cyclic orders (XYZ, YZX, ZXY)
        fun r(row: Int, col: Int) = m[row * 3 + col]
        val cosB = hypot(r(i, i), r(i, j))
        val b = atan2(s * r(i, k), cosB)
        // Lock when cos(b) is at rounding level of a unit matrix entry.
        return if (cosB > 1e-12) {
            EulerAngles(atan2(-s * r(j, k), r(k, k)), b, atan2(-s * r(i, j), r(i, i)), false)
        } else {
            EulerAngles(atan2(s * r(k, j), r(j, j)), b, 0.0, true)
        }
    }

    /** Whether this and [other] rotate every vector the same way within [toleranceRad]. */
    public fun isClose(other: Rotation3, toleranceRad: Double): Boolean = angleTo(other) <= toleranceRad

    override fun equals(other: Any?): Boolean =
        other is Rotation3 && w == other.w && x == other.x && y == other.y && z == other.z
    override fun hashCode(): Int = listOf(w, x, y, z).hashCode()
    override fun toString(): String = "Rotation3(w=$w, x=$x, y=$y, z=$z)"

    public companion object {
        public val IDENTITY: Rotation3 = Rotation3(1.0, 0.0, 0.0, 0.0)

        /** From quaternion components (scalar [w] first). Normalized; q and −q give the same rotation. */
        public fun fromQuaternion(w: Double, x: Double, y: Double, z: Double): Rotation3 = Rotation3(w, x, y, z)

        /** Active rotation by [angleRad] about [axis] (need not be unit; must be nonzero), right-hand rule. */
        public fun fromAxisAngle(axis: Vector3, angleRad: Double): Rotation3 {
            require(angleRad.isFinite()) { "Angle must be finite" }
            val u = axis.unit()
            val h = angleRad / 2
            val s = sin(h)
            return Rotation3(cos(h), u.x * s, u.y * s, u.z * s)
        }

        /** Rotation vector (axis × angle in radians); the zero vector gives the identity. Accurate for tiny angles. */
        public fun fromRotationVector(v: Vector3): Rotation3 {
            val theta = v.norm
            if (theta == 0.0) return IDENTITY
            val h = theta / 2
            // sin(h)/θ, written to stay accurate as θ → 0.
            val k = if (theta < 1e-4) 0.5 - theta * theta / 48 else sin(h) / theta
            return Rotation3(cos(h), v.x * k, v.y * k, v.z * k)
        }

        /** Rotation about a single axis. */
        public fun about(axis: Axis, angleRad: Double): Rotation3 = fromAxisAngle(when (axis) {
            Axis.X -> Vector3.X; Axis.Y -> Vector3.Y; Axis.Z -> Vector3.Z }, angleRad)

        /** From Euler angles (radians) in [sequence]. */
        public fun fromEuler(sequence: EulerSequence, first: Double, second: Double, third: Double): Rotation3 {
            val a = about(sequence.first, first); val b = about(sequence.second, second); val c = about(sequence.third, third)
            return if (sequence.intrinsic) a * b * c else c * b * a
        }

        /**
         * From a 3×3 rotation matrix listed row by row (column vectors, v′ = R·v). The matrix must be orthonormal with
         * determinant +1: max |RᵀR − I| and |det − 1| must not exceed [tolerance] (dimensionless; the default allows
         * accumulated double rounding, not a sloppy matrix). Reflections and scaled matrices are rejected; use
         * [SimilarityTransform3] for scale. Conversion uses Shepperd's method, stable for every rotation angle.
         */
        public fun fromMatrixRowMajor(r: DoubleArray, tolerance: Double = 1e-9): Rotation3 {
            require(r.size == 9 && r.all { it.isFinite() }) { "Rotation matrix needs 9 finite entries" }
            require(tolerance.isFinite() && tolerance > 0.0)
            requireRotation(r, tolerance)
            val trace = r[0] + r[4] + r[8]
            // Shepperd: pick the largest of 4w², 4x², 4y², 4z² to avoid dividing by a small number.
            val candidates = doubleArrayOf(trace, r[0], r[4], r[8])
            return when (candidates.indices.maxByOrNull { candidates[it] }!!) {
                0 -> { val s = 2 * sqrt(1 + trace); Rotation3(s / 4, (r[7] - r[5]) / s, (r[2] - r[6]) / s, (r[3] - r[1]) / s) }
                1 -> { val s = 2 * sqrt(1 + r[0] - r[4] - r[8]); Rotation3((r[7] - r[5]) / s, s / 4, (r[1] + r[3]) / s, (r[2] + r[6]) / s) }
                2 -> { val s = 2 * sqrt(1 - r[0] + r[4] - r[8]); Rotation3((r[2] - r[6]) / s, (r[1] + r[3]) / s, s / 4, (r[5] + r[7]) / s) }
                else -> { val s = 2 * sqrt(1 - r[0] - r[4] + r[8]); Rotation3((r[3] - r[1]) / s, (r[2] + r[6]) / s, (r[5] + r[7]) / s, s / 4) }
            }
        }

        /** As [fromMatrixRowMajor] for a matrix listed column by column (OpenGL/ARCore layout). */
        public fun fromMatrixColumnMajor(c: DoubleArray, tolerance: Double = 1e-9): Rotation3 {
            require(c.size == 9)
            return fromMatrixRowMajor(DoubleArray(9) { c[(it % 3) * 3 + it / 3] }, tolerance)
        }

        /** The rotation taking unit direction [from] to [to] by the smallest angle. For opposite directions an
         * arbitrary perpendicular axis is used (the rotation is then not unique). */
        public fun between(from: Vector3, to: Vector3): Rotation3 {
            val a = from.unit(); val b = to.unit()
            val c = a cross b
            val d = a dot b
            if (c.norm <= 1e-15 && d < 0) {
                val helper = if (abs(a.x) < 0.9) Vector3.X else Vector3.Y
                return fromAxisAngle(a cross helper, Math.PI)
            }
            // q = (1 + d, a × b) normalized: half-angle form, accurate except near opposite directions.
            return Rotation3(1 + d, c.x, c.y, c.z)
        }

        internal fun requireRotation(r: DoubleArray, tolerance: Double) {
            for (i in 0..2) for (j in 0..2) {
                val dot = r[i] * r[j] + r[3 + i] * r[3 + j] + r[6 + i] * r[6 + j]
                require(abs(dot - if (i == j) 1.0 else 0.0) <= tolerance) { "Matrix is not orthonormal" }
            }
            val det = r[0] * (r[4] * r[8] - r[5] * r[7]) - r[1] * (r[3] * r[8] - r[5] * r[6]) + r[2] * (r[3] * r[7] - r[4] * r[6])
            require(abs(det - 1.0) <= tolerance) { "Matrix is a reflection or not a rotation" }
        }
    }
}
