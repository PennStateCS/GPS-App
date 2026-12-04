package io.github.pennstatecs.geokit.geometry

import kotlin.math.abs

/**
 * A rigid transform p′ = R·p + t between two right-handed Cartesian frames in the same length unit (normally metres).
 * It maps coordinates in the **source** frame to the **target** frame. Composition reads right to left:
 * `(a * b).applyPoint(p) == a.applyPoint(b.applyPoint(p))`.
 *
 * Precision: with coordinates of magnitude L the result carries absolute rounding of order L·2⁻⁵³ per operation (about
 * 1 nm at 10⁷ m). For large projected or ECEF magnitudes, express points relative to a local origin first (see
 * [rebased]) so rotations act on small offsets.
 */
public class RigidTransform3(public val rotation: Rotation3, public val translation: Vector3) {
    public fun applyPoint(p: Vector3): Vector3 = rotation.apply(p) + translation

    /** Displacements and directions ignore translation. */
    public fun applyVector(v: Vector3): Vector3 = rotation.apply(v)

    /** Surface normals transform like vectors under a rigid transform. Returns a unit vector. */
    public fun applyNormal(n: Vector3): Vector3 = rotation.apply(n).unit()

    public fun inverse(): RigidTransform3 {
        val ri = rotation.inverse()
        return RigidTransform3(ri, -ri.apply(translation))
    }

    /** Apply [other] first, then this. */
    public operator fun times(other: RigidTransform3): RigidTransform3 =
        RigidTransform3(rotation * other.rotation, rotation.apply(other.translation) + translation)

    /** Homogeneous 4×4 matrix listed row by row (column vectors). */
    public fun homogeneousRowMajor(): DoubleArray = homogeneous(rotation.matrixRowMajor(), translation, 1.0, rowMajor = true)

    /** Homogeneous 4×4 matrix listed column by column (OpenGL/ARCore layout; translation in elements 12–14). */
    public fun homogeneousColumnMajor(): DoubleArray = homogeneous(rotation.matrixRowMajor(), translation, 1.0, rowMajor = false)

    /**
     * The same transform for points expressed relative to [sourceOrigin] (in the source frame) and [targetOrigin] (in
     * the target frame): q′ = R·q + (R·o_s + t − o_t). Use to keep large coordinates out of the rotation.
     */
    public fun rebased(sourceOrigin: Vector3, targetOrigin: Vector3): RigidTransform3 =
        RigidTransform3(rotation, rotation.apply(sourceOrigin) + translation - targetOrigin)

    override fun toString(): String = "RigidTransform3($rotation, $translation)"

    public companion object {
        public val IDENTITY: RigidTransform3 = RigidTransform3(Rotation3.IDENTITY, Vector3.ZERO)

        /** The transform taking frame-a coordinates to frame-b coordinates given each frame's transform to a common
         * frame w: b⁻¹ · a, i.e. (a: A→W, b: B→W) ↦ A→B. */
        public fun relative(aToWorld: RigidTransform3, bToWorld: RigidTransform3): RigidTransform3 = bToWorld.inverse() * aToWorld

        /** From a homogeneous row-major matrix with a proper rotation block and bottom row (0, 0, 0, 1). */
        public fun fromHomogeneousRowMajor(m: DoubleArray, tolerance: Double = 1e-9): RigidTransform3 {
            require(m.size == 16 && m.all { it.isFinite() })
            require(m[12] == 0.0 && m[13] == 0.0 && m[14] == 0.0 && m[15] == 1.0) { "Not an affine homogeneous matrix" }
            val r = doubleArrayOf(m[0], m[1], m[2], m[4], m[5], m[6], m[8], m[9], m[10])
            return RigidTransform3(Rotation3.fromMatrixRowMajor(r, tolerance), Vector3(m[3], m[7], m[11]))
        }

        /** From a homogeneous column-major matrix (OpenGL/ARCore layout). */
        public fun fromHomogeneousColumnMajor(c: DoubleArray, tolerance: Double = 1e-9): RigidTransform3 {
            require(c.size == 16)
            return fromHomogeneousRowMajor(DoubleArray(16) { c[(it % 4) * 4 + it / 4] }, tolerance)
        }
    }
}

/**
 * A similarity transform p′ = s·R·p + t with uniform positive [scale] (dimensionless). Maps source-frame coordinates to
 * the target frame. Composition reads right to left as for [RigidTransform3].
 */
public class SimilarityTransform3(public val scale: Double, public val rotation: Rotation3, public val translation: Vector3) {
    init { require(scale.isFinite() && scale > 0.0) { "Scale must be finite and positive" } }

    public fun applyPoint(p: Vector3): Vector3 = rotation.apply(p) * scale + translation
    public fun applyVector(v: Vector3): Vector3 = rotation.apply(v) * scale

    /** Uniform scale does not change normal directions: the rotated unit normal. */
    public fun applyNormal(n: Vector3): Vector3 = rotation.apply(n).unit()

    public fun inverse(): SimilarityTransform3 {
        val ri = rotation.inverse()
        return SimilarityTransform3(1.0 / scale, ri, -ri.apply(translation) * (1.0 / scale))
    }

    public operator fun times(other: SimilarityTransform3): SimilarityTransform3 = SimilarityTransform3(
        scale * other.scale, rotation * other.rotation, rotation.apply(other.translation) * scale + translation)

    public fun homogeneousRowMajor(): DoubleArray = homogeneous(rotation.matrixRowMajor(), translation, scale, rowMajor = true)
    public fun homogeneousColumnMajor(): DoubleArray = homogeneous(rotation.matrixRowMajor(), translation, scale, rowMajor = false)

    /** Scale difference from 1 in parts per million: (s − 1)·10⁶. */
    public val scalePpm: Double get() = (scale - 1.0) * 1e6

    public companion object {
        public fun of(rigid: RigidTransform3): SimilarityTransform3 = SimilarityTransform3(1.0, rigid.rotation, rigid.translation)
    }
}

/**
 * Normals under a general invertible linear map A (3×3, row-major, column vectors). The result is cof(A)·n normalized,
 * where cof(A) = det(A)·A⁻ᵀ is the cofactor matrix. For a triangle with edges e₁, e₂ and normal n ∝ e₁ × e₂, the
 * transformed edges satisfy (A·e₁) × (A·e₂) = cof(A)·(e₁ × e₂), so the result is exactly the normal of the transformed
 * triangle with its original winding, including under reflections (det < 0) and non-uniform scale. Null when A is
 * singular relative to its scale (|det| ≤ 10⁻¹⁴·max|aᵢⱼ|³).
 */
public object NormalTransform {
    public fun apply(linearRowMajor: DoubleArray, normal: Vector3): Vector3? {
        val a = linearRowMajor
        require(a.size == 9 && a.all { it.isFinite() })
        val c = doubleArrayOf(
            a[4] * a[8] - a[5] * a[7], a[5] * a[6] - a[3] * a[8], a[3] * a[7] - a[4] * a[6],
            a[2] * a[7] - a[1] * a[8], a[0] * a[8] - a[2] * a[6], a[1] * a[6] - a[0] * a[7],
            a[1] * a[5] - a[2] * a[4], a[2] * a[3] - a[0] * a[5], a[0] * a[4] - a[1] * a[3],
        )
        val det = a[0] * c[0] + a[1] * c[1] + a[2] * c[2]
        val scale = a.maxOf { abs(it) }
        if (scale == 0.0 || abs(det) <= 1e-14 * scale * scale * scale) return null
        val v = Vector3(
            c[0] * normal.x + c[1] * normal.y + c[2] * normal.z,
            c[3] * normal.x + c[4] * normal.y + c[5] * normal.z,
            c[6] * normal.x + c[7] * normal.y + c[8] * normal.z,
        )
        return if (v.norm == 0.0) null else v.unit()
    }
}

private fun homogeneous(r: DoubleArray, t: Vector3, s: Double, rowMajor: Boolean): DoubleArray {
    val rows = doubleArrayOf(
        s * r[0], s * r[1], s * r[2], t.x,
        s * r[3], s * r[4], s * r[5], t.y,
        s * r[6], s * r[7], s * r[8], t.z,
        0.0, 0.0, 0.0, 1.0,
    )
    return if (rowMajor) rows else DoubleArray(16) { rows[(it % 4) * 4 + it / 4] }
}
