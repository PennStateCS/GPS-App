package io.github.pennstatecs.geokit.models.generate

/** Allocation-free fan indices around vertex zero. The remaining vertices are an
 * ordered convex boundary. Short values are unsigned 16-bit render indices. */
public object ConvexFan {
    public fun buildFanIndices(pointCount: Int, out: ShortArray): Int {
        require(pointCount in 0..65535)
        val n = pointCount
        if (n < 3) return 0
        require(out.size>=3*n)
        var k = 0
        for (i in 1..n) {
            out[k++] = 0
            out[k++] = i.toShort()
            out[k++] = (if (i == n) 1 else i + 1).toShort()
        }
        return k
    }

}
