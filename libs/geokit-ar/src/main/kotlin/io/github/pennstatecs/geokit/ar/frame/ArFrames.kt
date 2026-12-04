package io.github.pennstatecs.geokit.ar.frame

/**
 * The frame conventions the AR maths relies on, in one place.
 *
 * - **ARCore world frame**: metres, right-handed, +Y up (against gravity). Its horizontal axes are
 *   arbitrary per session.
 * - **Geospatial anchor frame**: an anchor created with an identity rotation (as the app does) has
 *   East-Up-South axes: east = +X, up = +Y, **north = −Z**. A model's world matrix is
 *   `anchorWorld · correction`, so everything in the correction is expressed in this frame.
 * - **glTF model frame**: metres, +Y up. The app treats glTF +Z as north; the base correction turns it
 *   with R(180° about Y) so model +Z lands on anchor −Z (north) and model −X on anchor +X (east).
 * - **Matrices**: column-major `FloatArray(16)` as ARCore and OpenGL give them; element (row r,
 *   column c) is `m[c * 4 + r]`, translation is `m[12..14]`.
 * - **Screen**: pixels, origin top-left, y down. NDC: x right, y up, both −1..1.
 *
 * Every helper keeps the exact float expression of the code it replaced, so results are bit-identical.
 */
public object ArFrames {

    /** Anchor-frame (East-Up-South) vector → metres east / north / up. */
    public fun anchorToEnu(x: Float, y: Float, z: Float): FloatArray = floatArrayOf(x, -z, y)

    /** Metres east / north / up → anchor-frame (East-Up-South) x, y, z. */
    public fun enuToAnchor(eastM: Float, northM: Float, upM: Float): FloatArray = floatArrayOf(eastM, upM, -northM)

    /** Double-precision anchor EUS to ENU, without narrowing survey coordinates. */
    public fun anchorToEnu(x: Double, y: Double, z: Double): DoubleArray = doubleArrayOf(x, -z, y)

    /** Double-precision ENU to anchor EUS. */
    public fun enuToAnchor(eastM: Double, northM: Double, upM: Double): DoubleArray =
        doubleArrayOf(eastM, upM, -northM)

    /** Float renderer matrix applied to a double-precision authored point. */
    public fun transformPoint(m: FloatArray, x: Double, y: Double, z: Double): DoubleArray =
        DoubleArray(3) { i -> m[i]*x + m[i+4]*y + m[i+8]*z + m[i+12] }

    /** ENU point to homogeneous world coordinates; no temporary vector allocation. */
    public fun enuToWorldInto(m: FloatArray, eastM: Double, northM: Double, upM: Double,
        out: FloatArray): FloatArray {
        require(m.size == 16 && m.all { it.isFinite() } && out.size >= 4)
        for (i in 0..3) out[i] = (m[i]*eastM + m[i+4]*upM + m[i+8]*(-northM) + m[i+12]).toFloat()
        require((0..3).all { out[it].isFinite() })
        return out
    }

    /**
     * A world-frame direction expressed in the anchor frame: `Rᵀ · d`, where R is the rotation part of
     * [anchorWorld] (column-major; its columns are the anchor's X, Y, Z axes in world).
     */
    public fun worldDirToAnchor(anchorWorld: FloatArray, dx: Float, dy: Float, dz: Float): FloatArray = floatArrayOf(
        anchorWorld[0] * dx + anchorWorld[1] * dy + anchorWorld[2] * dz,
        anchorWorld[4] * dx + anchorWorld[5] * dy + anchorWorld[6] * dz,
        anchorWorld[8] * dx + anchorWorld[9] * dy + anchorWorld[10] * dz,
    )

    /** A world-frame displacement as metres east / north / up through [anchorWorld] (see [worldDirToAnchor]). */
    public fun worldDeltaToEnu(anchorWorld: FloatArray, dx: Float, dy: Float, dz: Float): FloatArray {
        val a = worldDirToAnchor(anchorWorld, dx, dy, dz)
        return anchorToEnu(a[0], a[1], a[2])
    }

    /** Column-major 4×4 matrix applied to a point (w = 1); returns x, y, z. */
    public fun transformPoint(m: FloatArray, x: Float, y: Float, z: Float): FloatArray = floatArrayOf(
        m[0] * x + m[4] * y + m[8] * z + m[12],
        m[1] * x + m[5] * y + m[9] * z + m[13],
        m[2] * x + m[6] * y + m[10] * z + m[14],
    )

    /**
     * Column-major 4×4 matrix times a 4-vector, summed in the same order as
     * `android.opengl.Matrix.multiplyMV`.
     */
    public fun multiplyMV(m: FloatArray, v: FloatArray): FloatArray {
        val x = v[0]; val y = v[1]; val z = v[2]; val w = v[3]
        return floatArrayOf(
            m[0] * x + m[4] * y + m[8] * z + m[12] * w,
            m[1] * x + m[5] * y + m[9] * z + m[13] * w,
            m[2] * x + m[6] * y + m[10] * z + m[14] * w,
            m[3] * x + m[7] * y + m[11] * z + m[15] * w,
        )
    }

    /**
     * Column-major `lhs · rhs`, accumulated in the same order as Android's native `Matrix.multiplyMM`
     * (r[i][k] = Σⱼ lhs[j][k]·rhs[i][j], j = 0..3, indices as column, row).
     */
    public fun multiplyMM(lhs: FloatArray, rhs: FloatArray): FloatArray {
        val r = FloatArray(16)
        for (i in 0 until 4) {
            val rhsI0 = rhs[i * 4]
            var r0 = lhs[0] * rhsI0
            var r1 = lhs[1] * rhsI0
            var r2 = lhs[2] * rhsI0
            var r3 = lhs[3] * rhsI0
            for (j in 1 until 4) {
                val rhsIj = rhs[i * 4 + j]
                r0 += lhs[j * 4] * rhsIj
                r1 += lhs[j * 4 + 1] * rhsIj
                r2 += lhs[j * 4 + 2] * rhsIj
                r3 += lhs[j * 4 + 3] * rhsIj
            }
            r[i * 4] = r0; r[i * 4 + 1] = r1; r[i * 4 + 2] = r2; r[i * 4 + 3] = r3
        }
        return r
    }

    /**
     * Inverse of a general column-major 4×4 matrix by cofactor expansion, computed in double precision. Null when the
     * matrix has a non-finite element, is singular (determinant zero relative to its scale), or the inverse overflows.
     */
    public fun invert(m: FloatArray): FloatArray? {
        require(m.size >= 16)
        if ((0 until 16).any { !m[it].isFinite() }) return null
        val a = DoubleArray(16) { m[it].toDouble() }
        val inv = DoubleArray(16)
        inv[0] = a[5] * a[10] * a[15] - a[5] * a[11] * a[14] - a[9] * a[6] * a[15] + a[9] * a[7] * a[14] + a[13] * a[6] * a[11] - a[13] * a[7] * a[10]
        inv[4] = -a[4] * a[10] * a[15] + a[4] * a[11] * a[14] + a[8] * a[6] * a[15] - a[8] * a[7] * a[14] - a[12] * a[6] * a[11] + a[12] * a[7] * a[10]
        inv[8] = a[4] * a[9] * a[15] - a[4] * a[11] * a[13] - a[8] * a[5] * a[15] + a[8] * a[7] * a[13] + a[12] * a[5] * a[11] - a[12] * a[7] * a[9]
        inv[12] = -a[4] * a[9] * a[14] + a[4] * a[10] * a[13] + a[8] * a[5] * a[14] - a[8] * a[6] * a[13] - a[12] * a[5] * a[10] + a[12] * a[6] * a[9]
        inv[1] = -a[1] * a[10] * a[15] + a[1] * a[11] * a[14] + a[9] * a[2] * a[15] - a[9] * a[3] * a[14] - a[13] * a[2] * a[11] + a[13] * a[3] * a[10]
        inv[5] = a[0] * a[10] * a[15] - a[0] * a[11] * a[14] - a[8] * a[2] * a[15] + a[8] * a[3] * a[14] + a[12] * a[2] * a[11] - a[12] * a[3] * a[10]
        inv[9] = -a[0] * a[9] * a[15] + a[0] * a[11] * a[13] + a[8] * a[1] * a[15] - a[8] * a[3] * a[13] - a[12] * a[1] * a[11] + a[12] * a[3] * a[9]
        inv[13] = a[0] * a[9] * a[14] - a[0] * a[10] * a[13] - a[8] * a[1] * a[14] + a[8] * a[2] * a[13] + a[12] * a[1] * a[10] - a[12] * a[2] * a[9]
        inv[2] = a[1] * a[6] * a[15] - a[1] * a[7] * a[14] - a[5] * a[2] * a[15] + a[5] * a[3] * a[14] + a[13] * a[2] * a[7] - a[13] * a[3] * a[6]
        inv[6] = -a[0] * a[6] * a[15] + a[0] * a[7] * a[14] + a[4] * a[2] * a[15] - a[4] * a[3] * a[14] - a[12] * a[2] * a[7] + a[12] * a[3] * a[6]
        inv[10] = a[0] * a[5] * a[15] - a[0] * a[7] * a[13] - a[4] * a[1] * a[15] + a[4] * a[3] * a[13] + a[12] * a[1] * a[7] - a[12] * a[3] * a[5]
        inv[14] = -a[0] * a[5] * a[14] + a[0] * a[6] * a[13] + a[4] * a[1] * a[14] - a[4] * a[2] * a[13] - a[12] * a[1] * a[6] + a[12] * a[2] * a[5]
        inv[3] = -a[1] * a[6] * a[11] + a[1] * a[7] * a[10] + a[5] * a[2] * a[11] - a[5] * a[3] * a[10] - a[9] * a[2] * a[7] + a[9] * a[3] * a[6]
        inv[7] = a[0] * a[6] * a[11] - a[0] * a[7] * a[10] - a[4] * a[2] * a[11] + a[4] * a[3] * a[10] + a[8] * a[2] * a[7] - a[8] * a[3] * a[6]
        inv[11] = -a[0] * a[5] * a[11] + a[0] * a[7] * a[9] + a[4] * a[1] * a[11] - a[4] * a[3] * a[9] - a[8] * a[1] * a[7] + a[8] * a[3] * a[5]
        inv[15] = a[0] * a[5] * a[10] - a[0] * a[6] * a[9] - a[4] * a[1] * a[10] + a[4] * a[2] * a[9] + a[8] * a[1] * a[6] - a[8] * a[2] * a[5]
        val det = a[0] * inv[0] + a[1] * inv[4] + a[2] * inv[8] + a[3] * inv[12]
        // Relative test: the determinant scales with the fourth power of the entries.
        val scale = a.maxOf { kotlin.math.abs(it) }
        if (!det.isFinite() || scale == 0.0 || kotlin.math.abs(det) <= 1e-14 * scale * scale * scale * scale) return null
        val out = FloatArray(16) { (inv[it] / det).toFloat() }
        return if (out.all { it.isFinite() }) out else null
    }

    /**
     * Camera position in world from a world→camera [view] matrix whose upper 3×3 is a rotation: c = −Rᵀ·t. Uses the
     * same float expression as the app code it replaced.
     */
    public fun cameraPosition(view: FloatArray): FloatArray = floatArrayOf(
        -(view[0] * view[12] + view[1] * view[13] + view[2] * view[14]),
        -(view[4] * view[12] + view[5] * view[13] + view[6] * view[14]),
        -(view[8] * view[12] + view[9] * view[13] + view[10] * view[14]),
    )

    /** A new column-major identity matrix. */
    public fun identity(): FloatArray = FloatArray(16).also { it[0] = 1f; it[5] = 1f; it[10] = 1f; it[15] = 1f }

    /** NDC x → screen pixels for a view [widthPx] wide. */
    public fun ndcToScreenX(ndcX: Float, widthPx: Int): Float = (ndcX + 1f) * 0.5f * widthPx

    /** NDC y (up) → screen pixels (down) for a view [heightPx] high. */
    public fun ndcToScreenY(ndcY: Float, heightPx: Int): Float = (1f - ndcY) * 0.5f * heightPx

    /** Screen x pixels → NDC x for a view [widthPx] wide. */
    public fun screenToNdcX(xPx: Float, widthPx: Int): Float = 2f * xPx / widthPx - 1f

    /** Screen y pixels (down) → NDC y (up) for a view [heightPx] high. */
    public fun screenToNdcY(yPx: Float, heightPx: Int): Float = 1f - 2f * yPx / heightPx
}
