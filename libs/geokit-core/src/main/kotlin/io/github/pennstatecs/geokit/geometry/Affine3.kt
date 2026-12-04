package io.github.pennstatecs.geokit.geometry

import kotlin.math.abs
import kotlin.math.cbrt


/** An axis-aligned box [min, max] (inclusive). A box with min = max on an axis is flat on that axis, which is allowed. */
public class Box3(public val min: Vector3, public val max: Vector3) {
    init {
        require(listOf(min.x, min.y, min.z, max.x, max.y, max.z).all(Double::isFinite)) { "Box corners must be finite" }
        require(min.x <= max.x && min.y <= max.y && min.z <= max.z) { "Box min must not exceed max" }
    }
    public val centre: Vector3 get() = Vector3(min.x + (max.x - min.x) / 2, min.y + (max.y - min.y) / 2, min.z + (max.z - min.z) / 2)
    public val halfExtent: Vector3 get() = Vector3((max.x - min.x) / 2, (max.y - min.y) / 2, (max.z - min.z) / 2)
    /** The eight corners, x varying fastest. */
    public fun corners(): List<Vector3> = (0 until 8).map { Vector3(if (it and 1 == 0) min.x else max.x, if (it and 2 == 0) min.y else max.y, if (it and 4 == 0) min.z else max.z) }
    public fun contains(p: Vector3): Boolean = p.x in min.x..max.x && p.y in min.y..max.y && p.z in min.z..max.z
    override fun toString(): String = "Box3($min, $max)"

    public companion object {
        /** The smallest box containing [points]; throws for an empty list. */
        public fun of(points: Iterable<Vector3>): Box3 {
            var lo: Vector3? = null; var hi: Vector3? = null
            for (p in points) {
                lo = lo?.let { Vector3(minOf(it.x, p.x), minOf(it.y, p.y), minOf(it.z, p.z)) } ?: p
                hi = hi?.let { Vector3(maxOf(it.x, p.x), maxOf(it.y, p.y), maxOf(it.z, p.z)) } ?: p
            }
            require(lo != null && hi != null) { "No points" }
            return Box3(lo, hi)
        }
    }
}

/**
 * A general affine map p′ = A·p + t (A a 3×3 row-major matrix, column vectors), source frame → target frame.
 *
 * This is the type for model placement chains, which are not always similarities: model units and axis permutations are
 * linear, embedded model (glTF node) matrices may carry non-uniform scale, and [io.github.pennstatecs.geokit.georef.ModelGeoreferencing]
 * scales horizontally but never vertically. Composition reads right to left, as for [RigidTransform3]:
 * `(a * b).applyPoint(p) == a.applyPoint(b.applyPoint(p))`.
 *
 * Precision: keep large coordinates out of A by expressing the chain about local origins ([rebased]); see
 * [ModelPlacementPipeline], which does this for whole placement chains.
 */
public class Affine3(linearRowMajor: DoubleArray, public val translation: Vector3) {
    private val a = linearRowMajor.copyOf()

    init {
        require(a.size == 9 && a.all(Double::isFinite)) { "Linear part must be 9 finite values" }
        require(translation.x.isFinite() && translation.y.isFinite() && translation.z.isFinite()) { "Translation must be finite" }
    }

    public fun linearRowMajor(): DoubleArray = a.copyOf()

    public fun applyPoint(p: Vector3): Vector3 = applyVector(p) + translation

    /** Displacements and directions: A·v (no translation). */
    public fun applyVector(v: Vector3): Vector3 = Vector3(
        a[0] * v.x + a[1] * v.y + a[2] * v.z, a[3] * v.x + a[4] * v.y + a[5] * v.z, a[6] * v.x + a[7] * v.y + a[8] * v.z)

    /**
     * Unit surface normal after the map: cof(A)·n normalised ([NormalTransform]), correct under non-uniform scale and
     * reflection and keeping the triangle's winding. Null when A is singular relative to its scale.
     */
    public fun applyNormal(n: Vector3): Vector3? = NormalTransform.apply(a, n)

    public val determinant: Double get() = a[0] * (a[4] * a[8] - a[5] * a[7]) - a[1] * (a[3] * a[8] - a[5] * a[6]) + a[2] * (a[3] * a[7] - a[4] * a[6])

    /** True when the map reverses orientation (det A < 0): triangle winding flips. */
    public val isReflection: Boolean get() = determinant < 0

    /** Apply [other] first, then this. */
    public operator fun times(other: Affine3): Affine3 {
        val b = other.a
        val c = DoubleArray(9) { k -> val i = k / 3; val j = k % 3; a[3 * i] * b[j] + a[3 * i + 1] * b[3 + j] + a[3 * i + 2] * b[6 + j] }
        return Affine3(c, applyVector(other.translation) + translation)
    }

    /**
     * The inverse map, or null when A is singular relative to its own scale (|det A| ≤ 10⁻¹² · ‖A‖³ with ‖A‖ the largest
     * |aᵢⱼ|). Computed from the adjugate on a scaled copy so extreme magnitudes do not overflow.
     */
    public fun inverse(): Affine3? {
        val m = a.maxOf { abs(it) }
        if (m == 0.0) return null
        val s = DoubleArray(9) { a[it] / m }
        val c = doubleArrayOf(
            s[4] * s[8] - s[5] * s[7], s[2] * s[7] - s[1] * s[8], s[1] * s[5] - s[2] * s[4],
            s[5] * s[6] - s[3] * s[8], s[0] * s[8] - s[2] * s[6], s[2] * s[3] - s[0] * s[5],
            s[3] * s[7] - s[4] * s[6], s[1] * s[6] - s[0] * s[7], s[0] * s[4] - s[1] * s[3])
        val det = s[0] * c[0] + s[1] * c[3] + s[2] * c[6]
        if (abs(det) <= 1e-12) return null
        val inv = DoubleArray(9) { c[it] / (det * m) }
        val r = Affine3(inv, Vector3.ZERO)
        return Affine3(inv, -r.applyVector(translation))
    }

    /**
     * Uniform scale and rotation when A = s·R with R a proper rotation (within [tolerance] relative to s), else null.
     * A reflection is not a similarity in this sense and returns null.
     */
    public fun toSimilarity(tolerance: Double = 1e-9): SimilarityTransform3? {
        val det = determinant
        if (!(det > 0)) return null
        val s = cbrt(det)
        val r = DoubleArray(9) { a[it] / s }
        for (i in 0..2) for (j in 0..2) {
            val d = r[3 * i] * r[3 * j] + r[3 * i + 1] * r[3 * j + 1] + r[3 * i + 2] * r[3 * j + 2]
            if (abs(d - if (i == j) 1.0 else 0.0) > tolerance) return null
        }
        return SimilarityTransform3(s, Rotation3.fromMatrixRowMajor(r, tolerance * 10), translation)
    }

    /**
     * The exact axis-aligned box of the image of [box] under this map: centre ↦ A·c + t, half extents ↦ |A|·h
     * (element-wise absolute values). This equals the box of the eight transformed corners.
     */
    public fun transformBox(box: Box3): Box3 {
        val c = applyPoint(box.centre); val h = box.halfExtent
        val e = Vector3(abs(a[0]) * h.x + abs(a[1]) * h.y + abs(a[2]) * h.z, abs(a[3]) * h.x + abs(a[4]) * h.y + abs(a[5]) * h.z,
            abs(a[6]) * h.x + abs(a[7]) * h.y + abs(a[8]) * h.z)
        return Box3(c - e, c + e)
    }

    /** The same map for points given relative to [sourceOrigin], producing coordinates relative to [targetOrigin]. */
    public fun rebased(sourceOrigin: Vector3, targetOrigin: Vector3): Affine3 =
        Affine3(a, applyVector(sourceOrigin) + translation - targetOrigin)

    /** Homogeneous 4×4, row by row. */
    public fun homogeneousRowMajor(): DoubleArray = doubleArrayOf(a[0], a[1], a[2], translation.x, a[3], a[4], a[5], translation.y,
        a[6], a[7], a[8], translation.z, 0.0, 0.0, 0.0, 1.0)

    /** Homogeneous 4×4, column by column (OpenGL / ARCore / glTF layout). */
    public fun homogeneousColumnMajor(): DoubleArray = homogeneousRowMajor().let { m -> DoubleArray(16) { m[(it % 4) * 4 + it / 4] } }

    /** Largest absolute difference of the linear parts and of the translations, for comparisons in tests and diagnostics. */
    public fun maxDifference(other: Affine3): Pair<Double, Double> =
        a.indices.maxOf { abs(a[it] - other.a[it]) } to (translation - other.translation).norm

    override fun toString(): String = "Affine3(${a.toList()}, $translation)"

    public companion object {
        public val IDENTITY: Affine3 = Affine3(doubleArrayOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0), Vector3.ZERO)

        public fun of(t: RigidTransform3): Affine3 = Affine3(t.rotation.matrixRowMajor(), t.translation)
        public fun of(t: SimilarityTransform3): Affine3 = Affine3(t.rotation.matrixRowMajor().map { it * t.scale }.toDoubleArray(), t.translation)
        public fun translation(t: Vector3): Affine3 = Affine3(IDENTITY.a, t)

        /** Uniform scale [s] (> 0) about [pivot]: p′ = pivot + s·(p − pivot). */
        public fun scaleAbout(pivot: Vector3, s: Double): Affine3 {
            require(s.isFinite() && s > 0) { "Scale must be finite and positive" }
            return Affine3(doubleArrayOf(s, 0.0, 0.0, 0.0, s, 0.0, 0.0, 0.0, s), pivot - pivot * s)
        }

        /** Rotation [r] about [pivot]: p′ = pivot + R·(p − pivot). */
        public fun rotationAbout(pivot: Vector3, r: Rotation3): Affine3 = Affine3(r.matrixRowMajor(), pivot - r.apply(pivot))

        /** Diagonal (possibly non-uniform) scale, for example a unit conversion or a horizontal-only factor. */
        public fun diagonal(sx: Double, sy: Double, sz: Double): Affine3 = Affine3(doubleArrayOf(sx, 0.0, 0.0, 0.0, sy, 0.0, 0.0, 0.0, sz), Vector3.ZERO)

        /** From a homogeneous row-major 4×4 with bottom row (0, 0, 0, 1). */
        public fun fromHomogeneousRowMajor(m: DoubleArray): Affine3 {
            require(m.size == 16 && m.all(Double::isFinite)) { "Expected 16 finite values" }
            require(m[12] == 0.0 && m[13] == 0.0 && m[14] == 0.0 && m[15] == 1.0) { "Not an affine homogeneous matrix (projective row)" }
            return Affine3(doubleArrayOf(m[0], m[1], m[2], m[4], m[5], m[6], m[8], m[9], m[10]), Vector3(m[3], m[7], m[11]))
        }

        /** From a homogeneous column-major 4×4 (glTF `matrix`, OpenGL). */
        public fun fromHomogeneousColumnMajor(c: DoubleArray): Affine3 {
            require(c.size == 16) { "Expected 16 values" }
            return fromHomogeneousRowMajor(DoubleArray(16) { c[(it % 4) * 4 + it / 4] })
        }

        /** glTF TRS: translation, unit quaternion rotation, then non-uniform scale: M = T·R·S. */
        public fun fromTrs(translation: Vector3, rotation: Rotation3, scale: Vector3): Affine3 {
            require(scale.x.isFinite() && scale.y.isFinite() && scale.z.isFinite()) { "Scale must be finite" }
            return translation(translation) * of(RigidTransform3(rotation, Vector3.ZERO)) * diagonal(scale.x, scale.y, scale.z)
        }
    }
}

/**
 * A physical adjustment of a model about a [pivot]: uniform scale [scale] and rotation [rotation] about the pivot, then
 * [translation]: p′ = pivot + s·R·(p − pivot) + d. All in one frame (normally the target working frame, metres).
 *
 * This moves the MODEL relative to the frame. It is not a coordinate transformation between frames and must not be
 * confused with a registration correction (which changes where the frame is believed to be).
 *
 * Re-expressing about another pivot keeps the map ([aboutPivot]); [then] composes increments; [toSimilarity] gives the
 * equivalent [SimilarityTransform3].
 */
public class PivotAdjustment(
    public val pivot: Vector3,
    public val rotation: Rotation3 = Rotation3.IDENTITY,
    public val scale: Double = 1.0,
    public val translation: Vector3 = Vector3.ZERO,
) {
    init {
        require(pivot.x.isFinite() && pivot.y.isFinite() && pivot.z.isFinite()) { "Pivot must be finite" }
        require(scale.isFinite() && scale > 0) { "Scale must be finite and positive" }
        require(translation.x.isFinite() && translation.y.isFinite() && translation.z.isFinite()) { "Translation must be finite" }
    }

    public fun applyPoint(p: Vector3): Vector3 = pivot + rotation.apply(p - pivot) * scale + translation

    /** p′ = s·R·p + (pivot − s·R·pivot + d). */
    public fun toSimilarity(): SimilarityTransform3 = SimilarityTransform3(scale, rotation, pivot - rotation.apply(pivot) * scale + translation)

    public fun toAffine(): Affine3 = Affine3.of(toSimilarity())

    /** The same map written about [newPivot]: rotation and scale unchanged, translation adjusted. */
    public fun aboutPivot(newPivot: Vector3): PivotAdjustment = fromSimilarity(toSimilarity(), newPivot)

    /** This adjustment followed by [next] (both in the same frame), expressed about this pivot. */
    public fun then(next: PivotAdjustment): PivotAdjustment = fromSimilarity(next.toSimilarity() * toSimilarity(), pivot)

    /** The adjustment that undoes this one, about the same pivot. */
    public fun inverse(): PivotAdjustment = fromSimilarity(toSimilarity().inverse(), pivot)

    override fun toString(): String = "PivotAdjustment(pivot=$pivot, rotation=$rotation, scale=$scale, translation=$translation)"

    public companion object {
        /** Any similarity written about [pivot]: d = S(pivot) − pivot. */
        public fun fromSimilarity(s: SimilarityTransform3, pivot: Vector3): PivotAdjustment =
            PivotAdjustment(pivot, s.rotation, s.scale, s.applyPoint(pivot) - pivot)

        /**
         * Absolute ↔ relative. Given the previous absolute placement [from] and the new one [to] (both source → frame),
         * the frame-side increment D with to = D·from is to · from⁻¹ (an adjustment applied in the frame, after the
         * existing placement); null when [from] is singular.
         */
        public fun frameIncrement(from: Affine3, to: Affine3): Affine3? = from.inverse()?.let { to * it }

        /** The model-side increment M with to = from·M (applied in model coordinates, before the existing placement). */
        public fun modelIncrement(from: Affine3, to: Affine3): Affine3? = from.inverse()?.let { it * to }
    }
}

