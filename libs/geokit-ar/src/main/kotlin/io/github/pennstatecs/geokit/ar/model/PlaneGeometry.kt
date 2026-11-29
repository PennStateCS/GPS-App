package io.github.pennstatecs.geokit.ar.model

import kotlin.math.abs
import kotlin.math.sqrt

/** Allocation-free convex XZ polygon queries in an orthonormal plane pose.
 * The input loop must be convex and ordered. The caller owns buffers. */
public object PlaneGeometry {
    public fun closestDistance(polygon: FloatArray, pointCount: Int, pose: FloatArray, camX: Float, camY: Float, camZ: Float): Float {
        val n = pointCount
        if (n < 1) return Float.MAX_VALUE
        // World → plane-local for a rigid pose: R^T (p − t).
        val dx = camX - pose[12]; val dy = camY - pose[13]; val dz = camZ - pose[14]
        val lx = pose[0] * dx + pose[1] * dy + pose[2] * dz
        val ly = pose[4] * dx + pose[5] * dy + pose[6] * dz
        val lz = pose[8] * dx + pose[9] * dy + pose[10] * dz
        if (n >= 3 && insideConvex(polygon, n, lx, lz)) return abs(ly)
        var best = Float.MAX_VALUE
        for (i in 0 until n) {
            val j = (i + 1) % n
            val d = segmentDistance(lx, lz, polygon[2 * i], polygon[2 * i + 1], polygon[2 * j], polygon[2 * j + 1])
            if (d < best) best = d
        }
        return sqrt(best * best + ly * ly)
    }

    public fun insideConvex(p: FloatArray, n: Int, x: Float, z: Float): Boolean {
        var sign = 0
        for (i in 0 until n) {
            val j = (i + 1) % n
            val ax = p[2 * i]; val az = p[2 * i + 1]; val bx = p[2 * j]; val bz = p[2 * j + 1]
            val cross = (bx - ax) * (z - az) - (bz - az) * (x - ax)
            if (cross != 0f) {
                val s = if (cross > 0f) 1 else -1
                if (sign == 0) sign = s else if (s != sign) return false
            }
        }
        return true
    }

    public fun segmentDistance(px: Float, pz: Float, ax: Float, az: Float, bx: Float, bz: Float): Float {
        val vx = bx - ax; val vz = bz - az
        val len2 = vx * vx + vz * vz
        val t = if (len2 == 0f) 0f else (((px - ax) * vx + (pz - az) * vz) / len2).coerceIn(0f, 1f)
        val qx = ax + t * vx - px; val qz = az + t * vz - pz
        return sqrt(qx * qx + qz * qz)
    }

}
