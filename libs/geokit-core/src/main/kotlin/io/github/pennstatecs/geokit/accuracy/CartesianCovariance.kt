package io.github.pennstatecs.geokit.accuracy

import kotlin.math.*

/** Symmetric Cartesian covariance in m², ordered x,y,z. The caller owns the frame convention.
 * Finite positive-semidefinite matrices, including singular matrices, are supported.
 * PSD validation allows a relative tolerance of 1e-12 for roundoff, on each pairwise bound |c| ≤ √a·√b and on the
 * correlation determinant, so singular covariances produced by rotation or propagation are accepted.
 */
public class CartesianCovariance(
    public val xx: Double, public val yy: Double, public val zz: Double,
    public val xy: Double, public val xz: Double, public val yz: Double,
) {
    init {
        require(listOf(xx, yy, zz).all { it.isFinite() && it >= 0.0 })
        require(listOf(xy, xz, yz).all { it.isFinite() })
        val a = correlation(xx, yy, xy)
        val b = correlation(xx, zz, xz)
        val c = correlation(yy, zz, yz)
        require(1.0 + 2.0*a*b*c - a*a - b*b - c*c >= -1e-12) { "Covariance is not positive semidefinite" }
    }

    /** Fresh row-major matrix, in square metres. */
    public fun matrix(): DoubleArray = doubleArrayOf(xx, xy, xz, xy, yy, yz, xz, yz, zz)

    /** Horizontal marginal when x=east and y=north; not conditional on height. */
    public fun horizontal(): HorizontalCovariance = HorizontalCovariance(xx, yy, xy)

    /** Propagate through a supplied 3×3 row-major linear map/Jacobian: J C Jᵀ.
     * No datum, epoch, model uncertainty or nonlinear correction is inferred. Roundoff tolerances are relative to the size
     * of each output term (Σ |Jᵢₖ Cₖₗ Jⱼₗ|), so a Jacobian that amplifies the input and a singular result (e.g. a column
     * of zeros) are accepted, while a genuinely indefinite result is not.
     */
    public fun transform(jacobian: DoubleArray): CartesianCovariance {
        require(jacobian.size == 9 && jacobian.all { it.isFinite() })
        val scale = maxOf(xx, yy, zz)
        if (scale == 0.0) return CartesianCovariance(0.0,0.0,0.0,0.0,0.0,0.0)
        val c = matrix().map { it / scale }
        fun element(i: Int, j: Int): Double {
            var sum = 0.0
            for (k in 0..2) for (l in 0..2) sum += jacobian[3*i+k]*c[3*k+l]*jacobian[3*j+l]
            require(sum.isFinite()) { "Covariance transformation overflow" }
            return sum
        }
        fun magnitude(i: Int, j: Int): Double {
            var sum = 0.0
            for (k in 0..2) for (l in 0..2) sum += abs(jacobian[3*i+k]*c[3*k+l]*jacobian[3*j+l])
            return sum
        }
        val mag = DoubleArray(3) { magnitude(it, it) }
        val d = DoubleArray(3) { i ->
            val v = element(i,i)
            require(v >= -ROUNDOFF*mag[i]) { "Negative transformed variance" }
            max(0.0,v)*scale
        }
        require(d.all { it.isFinite() }) { "Covariance transformation overflow" }
        fun cross(i: Int,j: Int): Double {
            val v = (element(i,j)*0.5 + element(j,i)*0.5)*scale
            val bound = sqrt(d[i])*sqrt(d[j])
            require(v.isFinite())
            // Each variance may be off by ROUNDOFF·magnitude (it can be a cancellation, e.g. a singular result), so the
            // admissible bound uses the variances widened by that error.
            val slack = sqrt(d[i] + ROUNDOFF*mag[i]*scale)*sqrt(d[j] + ROUNDOFF*mag[j]*scale)
            require(abs(v) <= slack) { "Transformed covariance is not positive semidefinite" }
            return v.coerceIn(-bound,bound)
        }
        return CartesianCovariance(d[0],d[1],d[2],cross(0,1),cross(0,2),cross(1,2))
    }

    /** ECEF covariance to local east/north/up at geodetic latitude and longitude (degrees). */
    public fun ecefToEnu(latDeg: Double, lonDeg: Double): CartesianCovariance = transform(rotation(latDeg,lonDeg))

    /** Local east/north/up covariance to ECEF, at the same origin. */
    public fun enuToEcef(latDeg: Double, lonDeg: Double): CartesianCovariance {
        val r = rotation(latDeg,lonDeg)
        return transform(DoubleArray(9) { i -> r[(i%3)*3+i/3] })
    }

    private fun correlation(a: Double,b: Double,c: Double): Double {
        val bound = sqrt(a)*sqrt(b)
        require(abs(c) <= bound * (1.0 + PSD_TOLERANCE)) { "Invalid cross covariance" }
        return if (bound == 0.0) 0.0 else (c/bound).coerceIn(-1.0, 1.0)
    }

    private companion object {
        const val PSD_TOLERANCE = 1e-12
        /** Relative roundoff allowed in a propagated term (a few hundred ulps of its magnitude). */
        const val ROUNDOFF = 1e-13
    }

    private fun rotation(lat: Double,lon: Double): DoubleArray {
        require(lat in -90.0..90.0 && lon in -180.0..180.0)
        val p = Math.toRadians(lat); val l = Math.toRadians(lon)
        return doubleArrayOf(-sin(l),cos(l),0.0,-sin(p)*cos(l),-sin(p)*sin(l),cos(p),cos(p)*cos(l),cos(p)*sin(l),sin(p))
    }
}
