package io.github.pennstatecs.geokit.stats
import io.github.pennstatecs.geokit.accuracy.CartesianCovariance
import kotlin.math.sqrt

/** Online sample covariance in a fixed Cartesian metre frame. Not thread-safe.
 * Samples are accumulated relative to the first one, so ECEF-sized offsets do not cost precision in the spread.
 * Describes sample repeatability, not the uncertainty of a correlated sample mean.
 */
public class RunningCartesianCovariance {
    public var count: Long=0
        private set
    private var origin=DoubleArray(3)
    private var mean=DoubleArray(3)
    private var sums=DoubleArray(6)
    public fun push(xM:Double,yM:Double,zM:Double) {
        val raw=doubleArrayOf(xM,yM,zM)
        require(raw.all(Double::isFinite)); check(count<Long.MAX_VALUE)
        val o=if(count==0L) raw else origin
        val p=DoubleArray(3){raw[it]-o[it]}
        require(p.all(Double::isFinite)) { "Sample covariance overflow" }
        val n=count+1
        val d=DoubleArray(3){p[it]-mean[it]}
        val next=DoubleArray(3){mean[it]+d[it]/n}
        val f=(count.toDouble()/n)
        val a=sums.copyOf()
        val pairs=arrayOf(0 to 0,1 to 1,2 to 2,0 to 1,0 to 2,1 to 2)
        for(i in pairs.indices) { val (j,k)=pairs[i]; a[i]+=(d[j]*f)*d[k] }
        require(next.all(Double::isFinite)&&a.all(Double::isFinite)&&(0..2).all{(o[it]+next[it]).isFinite()}) { "Sample covariance overflow" }
        origin=o; mean=next; sums=a; count=n
    }
    public fun meanM():DoubleArray?=if(count==0L)null else DoubleArray(3){origin[it]+mean[it]}
    public fun sampleCovariance():CartesianCovariance? {
        if(count<2)return null
        val a=DoubleArray(6){sums[it]/(count-1)}
        fun cross(i:Int,j:Int,k:Int):Double {
            val bound=sqrt(a[i])*sqrt(a[j])
            return a[k].coerceIn(-bound,bound)
        }
        return CartesianCovariance(a[0],a[1],a[2],cross(0,1,3),cross(0,2,4),cross(1,2,5))
    }
    public fun reset() { count=0; origin=DoubleArray(3); mean=DoubleArray(3); sums=DoubleArray(6) }
}
