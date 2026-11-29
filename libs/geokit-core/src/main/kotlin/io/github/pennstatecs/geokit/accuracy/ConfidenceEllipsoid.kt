package io.github.pennstatecs.geokit.accuracy

import kotlin.math.*

/** Principal semi-axes in descending order, metres; directions are corresponding unit vectors
 * in the input Cartesian frame (rows of a fresh 3x3 array). Directions in repeated eigenspaces
 * are not unique. Gaussian probability assumes a full-rank three-dimensional error model;
 * the same chi-square scaling is conservative for singular covariance.
 */
public class ConfidenceEllipsoid internal constructor(
    axes: DoubleArray, directions: DoubleArray, public val probability: Double
) {
    private val a = axes.copyOf()
    private val d = directions.copyOf()
    public fun semiAxesM(): DoubleArray = a.copyOf()
    public fun directions(): DoubleArray = d.copyOf()
}

/** Symmetric eigensolver for the small covariance matrix, using orthogonal Jacobi rotations. */
internal object CovarianceEigen {
    fun solve(c: CartesianCovariance): Pair<DoubleArray, DoubleArray> {
        val scale = maxOf(c.xx,c.yy,c.zz)
        val v = DoubleArray(9) { if (it%4==0) 1.0 else 0.0 }
        if (scale==0.0) return DoubleArray(3) to v
        val a = c.matrix().map { it/scale }.toDoubleArray()
        repeat(64) {
            var p=0; var q=1
            for (i in 0..2) for (j in i+1..2)
                if (abs(a[3*i+j])>abs(a[3*p+q])) { p=i; q=j }
            val apq=a[3*p+q]
            if (abs(apq)<=1e-15) return result(a,v,scale)
            val theta=0.5*atan2(2*apq,a[3*q+q]-a[3*p+p])
            val cs=cos(theta); val sn=sin(theta)
            val pp=a[3*p+p]; val qq=a[3*q+q]
            for (k in 0..2) if (k!=p && k!=q) {
                val kp=a[3*k+p]; val kq=a[3*k+q]
                a[3*k+p]=cs*kp-sn*kq; a[3*p+k]=a[3*k+p]
                a[3*k+q]=sn*kp+cs*kq; a[3*q+k]=a[3*k+q]
            }
            a[3*p+p]=cs*cs*pp-2*cs*sn*apq+sn*sn*qq
            a[3*q+q]=sn*sn*pp+2*cs*sn*apq+cs*cs*qq
            a[3*p+q]=0.0; a[3*q+p]=0.0
            for (k in 0..2) {
                val kp=v[3*k+p]; val kq=v[3*k+q]
                v[3*k+p]=cs*kp-sn*kq; v[3*k+q]=sn*kp+cs*kq
            }
        }
        error("Covariance eigensolver did not converge")
    }
    private fun result(a:DoubleArray,v:DoubleArray,scale:Double):Pair<DoubleArray,DoubleArray> {
        val order=(0..2).sortedByDescending { a[4*it] }
        val sigma=DoubleArray(3) { i ->
            val x=a[4*order[i]]
            require(x>=-1e-12) { "Covariance is not positive semidefinite" }
            sqrt(max(0.0,x))*sqrt(scale)
        }
        return sigma to DoubleArray(9) { i -> v[3*(i%3)+order[i/3]] }
    }
}

/** Three-dimensional Gaussian confidence ellipsoid. Probability in [1e-6, 1-1e-12].
 * Quantile obtained by bisection of the chi-square(3) survival function.
 */
public fun CartesianCovariance.confidenceEllipsoid(probability: Double): ConfidenceEllipsoid {
    require(probability in 1e-6..(1.0-1e-12))
    // Regularized upper gamma for shape 3/2: erfc(sqrt(q/2)) + sqrt(2q/pi)*exp(-q/2).
    // erfc via the standard convergent incomplete-gamma series / continued fraction.
    fun survival(q:Double):Double {
        val x=q/2
        if (x==0.0) return 1.0
        val a=1.5
        val factor=exp(a*ln(x)-x-ln(sqrt(PI)/2))
        if(x<a+1) {
            var term=1/a; var sum=term
            for(i in 1..10000) { term*=x/(a+i); sum+=term; if(abs(term)<abs(sum)*1e-15) break }
            return 1-factor*sum
        }
        var b=x+1-a; var c=1e300; var d=1/b; var h=d
        for(i in 1..10000) {
            val an=-i*(i-a); b+=2
            d=an*d+b; if(abs(d)<1e-300)d=1e-300
            c=b+an/c; if(abs(c)<1e-300)c=1e-300
            d=1/d; val delta=d*c; h*=delta
            if(abs(delta-1)<1e-15) break
        }
        return factor*h
    }
    var lo=0.0; var hi=128.0
    repeat(100) { val m=(lo+hi)/2; if(survival(m)>1-probability) lo=m else hi=m }
    val factor=sqrt((lo+hi)/2)
    val (sigma, directions)=CovarianceEigen.solve(this)
    return ConfidenceEllipsoid(DoubleArray(3){sigma[it]*factor},directions,probability)
}
