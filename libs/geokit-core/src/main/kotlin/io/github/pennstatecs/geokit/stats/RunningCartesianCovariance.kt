package io.github.pennstatecs.geokit.stats
import io.github.pennstatecs.geokit.accuracy.CartesianCovariance
import kotlin.math.sqrt

/** Online sample covariance in a fixed Cartesian metre frame. Not thread-safe.
 * Describes sample repeatability, not the uncertainty of a correlated sample mean.
 */
public class RunningCartesianCovariance {
    public var count: Long=0
        private set
    private var mean=DoubleArray(3)
    private var sums=DoubleArray(6)
    public fun push(xM:Double,yM:Double,zM:Double) {
        val p=doubleArrayOf(xM,yM,zM)
        require(p.all(Double::isFinite)); check(count<Long.MAX_VALUE)
        val n=count+1
        val d=DoubleArray(3){p[it]-mean[it]}
        val next=DoubleArray(3){mean[it]+d[it]/n}
        val f=(count.toDouble()/n)
        val a=sums.copyOf()
        val pairs=arrayOf(0 to 0,1 to 1,2 to 2,0 to 1,0 to 2,1 to 2)
        for(i in pairs.indices) { val (j,k)=pairs[i]; a[i]+=(d[j]*f)*d[k] }
        require(next.all(Double::isFinite)&&a.all(Double::isFinite)) { "Sample covariance overflow" }
        mean=next; sums=a; count=n
    }
    public fun meanM():DoubleArray?=if(count==0L)null else mean.copyOf()
    public fun sampleCovariance():CartesianCovariance? {
        if(count<2)return null
        val a=DoubleArray(6){sums[it]/(count-1)}
        fun cross(i:Int,j:Int,k:Int):Double {
            val bound=sqrt(a[i])*sqrt(a[j])
            return a[k].coerceIn(-bound,bound)
        }
        return CartesianCovariance(a[0],a[1],a[2],cross(0,1,3),cross(0,2,4),cross(1,2,5))
    }
    public fun reset() { count=0; mean=DoubleArray(3); sums=DoubleArray(6) }
}
