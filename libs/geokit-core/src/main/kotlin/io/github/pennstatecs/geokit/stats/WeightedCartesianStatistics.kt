package io.github.pennstatecs.geokit.stats

import io.github.pennstatecs.geokit.accuracy.CartesianCovariance
import kotlin.math.sqrt

/** Online reliability-weighted Cartesian statistics. Weights are positive relative weights,
 * not frequency counts. The corrected covariance assumes independent observations with a
 * common covariance; it is not the uncertainty of a GNSS occupation mean.
 * Caller must serialize access. Coordinates share one fixed metre frame; samples are accumulated relative to the first
 * one, so ECEF-sized offsets do not cost precision. The reliability correction uses 2·Σᵢ<ⱼ wᵢwⱼ / Σw, which equals
 * Σw − Σw²/Σw without its cancellation for very unequal weights.
 */
public class WeightedCartesianStatistics {
    public var count: Long = 0
        private set
    private var scale = 0.0
    private var sum = 0.0
    private var squares = 0.0
    private var pairSum = 0.0
    private var origin = DoubleArray(3)
    private var mean = DoubleArray(3)
    private var m2 = DoubleArray(6)

    public fun push(xM: Double, yM: Double, zM: Double, weight: Double) {
        val raw = doubleArrayOf(xM,yM,zM)
        require(raw.all(Double::isFinite) && weight.isFinite() && weight > 0)
        val o = if (count == 0L) raw else origin
        val p = DoubleArray(3) { raw[it]-o[it] }
        require(p.all(Double::isFinite)) { "Statistics overflow" }
        check(count < Long.MAX_VALUE)
        val nextScale = maxOf(scale,weight)
        val ratio = if (count == 0L) 0.0 else scale/nextScale
        val old = sum*ratio
        val w = weight/nextScale
        require(w > 0 && (count == 0L || old > 0)) { "Unrepresentable weight ratio" }
        val total = old+w
        val d = DoubleArray(3) { p[it]-mean[it] }
        val nextMean = if (count == 0L) p else DoubleArray(3) { mean[it]+d[it]*(w/total) }
        val pairs = arrayOf(0 to 0,1 to 1,2 to 2,0 to 1,0 to 2,1 to 2)
        val nextM2 = DoubleArray(6) { i ->
            val (j,k)=pairs[i]
            if (count==0L) 0.0 else m2[i]*ratio+(d[j]*(old/total)*w)*d[k]
        }
        val nextSquares=squares*ratio*ratio+w*w
        val nextPairs=pairSum*ratio*ratio+old*w
        require(nextMean.all(Double::isFinite) && nextM2.all(Double::isFinite) &&
            total.isFinite() && nextSquares.isFinite() && nextPairs.isFinite() &&
            (0..2).all { (o[it]+nextMean[it]).isFinite() }) { "Statistics overflow" }
        origin=o; mean=nextMean; m2=nextM2; scale=nextScale; sum=total
        squares=nextSquares; pairSum=nextPairs; count++
    }

    public fun meanM(): DoubleArray? = if(count==0L) null else DoubleArray(3) { origin[it]+mean[it] }
    /** Kish effective sample size; does not correct for temporal correlation. */
    public fun effectiveSampleSize(): Double? = if(count==0L) null else (sum/sqrt(squares)).let{it*it}
    /** Weighted population spread, not Bessel corrected. */
    public fun populationCovariance(): CartesianCovariance? = if(count==0L) null else covariance(sum)
    /** Reliability-weight corrected covariance, null when redundancy is unavailable. */
    public fun sampleCovariance(): CartesianCovariance? {
        val divisor=if(sum>0) 2*pairSum/sum else 0.0
        return if(count<2 || divisor<=0) null else covariance(divisor)
    }
    private fun covariance(divisor:Double):CartesianCovariance {
        val v=DoubleArray(6){m2[it]/divisor}
        fun cross(i:Int,j:Int,k:Int):Double {
            val bound=sqrt(v[i])*sqrt(v[j])
            return v[k].coerceIn(-bound,bound)
        }
        return CartesianCovariance(v[0],v[1],v[2],cross(0,1,3),cross(0,2,4),cross(1,2,5))
    }
    public fun reset() { count=0;origin=DoubleArray(3);scale=0.0;sum=0.0;squares=0.0;pairSum=0.0;mean=DoubleArray(3);m2=DoubleArray(6) }
}
