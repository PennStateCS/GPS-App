package io.github.pennstatecs.geokit.gnss.simulation

import io.github.pennstatecs.geokit.local.LocalEnu
import io.github.pennstatecs.geokit.accuracy.CartesianCovariance
import java.time.Instant
import java.util.Random
import kotlin.math.*

/** A timed waypoint in the scenario's local ENU metre frame. Time is relative to scenario start. */
public class GnssWaypoint(public val elapsedMs:Long, public val eastM:Double,
    public val northM:Double, public val upM:Double) {
    init { require(elapsedMs>=0 && listOf(eastM,northM,upM).all(Double::isFinite)) }
}

/** Per-axis stationary standard deviations of a temporally correlated Gaussian error.
 * Correlation time zero gives independent epochs. Drift is a deterministic ENU velocity
 * in m/s, separate from the random error and from the true trajectory.
 */
public class GnssNoiseModel(
    public val eastSigmaM:Double,public val northSigmaM:Double,public val upSigmaM:Double,
    public val correlationTimeS:Double,public val eastDriftMps:Double,
    public val northDriftMps:Double,public val upDriftMps:Double
) {
    init {
        require(listOf(eastSigmaM,northSigmaM,upSigmaM,correlationTimeS).all{it.isFinite()&&it>=0})
        require(listOf(eastDriftMps,northDriftMps,upDriftMps).all(Double::isFinite))
    }
}

/** A scheduled local-frame waypoint scenario. Waypoints are interpolated linearly, with
 * outgoing velocity at internal vertices and zero velocity after the last waypoint.
 * Noise is a stationary first-order Gauss–Markov process, independently seeded on each
 * iteration; it continues during outages. No receiver accuracy or satellite physics inferred.
 * Never activates a live provider. Callbacks must be deterministic for repeatable results.
 */
public class WaypointGnss(
    private val latitudeDeg:Double,private val longitudeDeg:Double,private val heightM:Double,
    private val seed:Long,waypoints:List<GnssWaypoint>,private val noise:GnssNoiseModel
) {
    private val route=waypoints.toList()
    init {
        require(latitudeDeg in -90.0..90.0&&longitudeDeg in -180.0..180.0&&heightM.isFinite())
        require(route.isNotEmpty()&&route.first().elapsedMs==0L)
        require(route.zipWithNext().all{(a,b)->a.elapsedMs<b.elapsedMs})
    }
    public fun epochs(start:Instant,count:Int,intervalMs:Long,qualityAt:(Int)->Int,
        correctionAgeAt:(Int)->Double?):Sequence<SyntheticEpoch> {
        return epochsWithErrors(start,count,intervalMs,qualityAt,correctionAgeAt,emptyList(),null)
    }

    /** Optional persistent bias steps and cross-axis covariance of stationary noise (replaces independent sigmas).
     * Bias steps do not change truth velocity. Steps apply at and after their elapsed time, including outages.
     */
    public fun epochsWithErrors(start:Instant,count:Int,intervalMs:Long,qualityAt:(Int)->Int,
        correctionAgeAt:(Int)->Double?,biasSteps:List<GnssWaypoint>,covariance:CartesianCovariance?):Sequence<SyntheticEpoch> {
        require(count>=0&&intervalMs>0)
        val steps=biasSteps.toList()
        require(steps.zipWithNext().all{(a,b)->a.elapsedMs<b.elapsedMs})
        val factor=covariance?.let{gaussianFactor(it)}
        val dt=intervalMs/1000.0
        val alpha=if(noise.correlationTimeS==0.0)0.0 else exp(-dt/noise.correlationTimeS)
        val innovation=if(noise.correlationTimeS==0.0)1.0 else sqrt(-Math.expm1(-2*dt/noise.correlationTimeS))
        val frame=LocalEnu(latitudeDeg,longitudeDeg,heightM)
        val sigma=doubleArrayOf(noise.eastSigmaM,noise.northSigmaM,noise.upSigmaM)
        val drift=doubleArrayOf(noise.eastDriftMps,noise.northDriftMps,noise.upDriftMps)
        fun vector(p:GnssWaypoint)=doubleArrayOf(p.eastM,p.northM,p.upM)
        return sequence {
            val rng=Random(seed)
            fun draw():DoubleArray {
                val z=DoubleArray(3){rng.nextGaussian()}
                return if(factor==null) DoubleArray(3){z[it]*sigma[it]} else
                    DoubleArray(3){i->(0..2).sumOf{j->factor[3*i+j]*z[j]}}
            }
            val error=draw()
            val bias=DoubleArray(3)
            var nextStep=0
            var segment=0
            for(i in 0 until count){
                val elapsed=Math.multiplyExact(intervalMs,i.toLong())
                while(segment<route.lastIndex&&elapsed>=route[segment+1].elapsedMs)segment++
                val a=route[segment];val base=vector(a)
                val velocity=DoubleArray(3)
                if(segment<route.lastIndex){
                    val b=route[segment+1];val end=vector(b)
                    val duration=b.elapsedMs-a.elapsedMs
                    val fraction=(elapsed-a.elapsedMs).toDouble()/duration
                    for(k in 0..2){
                        velocity[k]=(end[k]-base[k])/(duration/1000.0)
                        base[k]+=(end[k]-base[k])*fraction
                    }
                }
                if(i>0){val z=draw();for(k in 0..2)error[k]=alpha*error[k]+innovation*z[k]}
                while(nextStep<steps.size&&steps[nextStep].elapsedMs<=elapsed){
                    val step=vector(steps[nextStep++]);for(k in 0..2)bias[k]+=step[k]
                }
                val observed=DoubleArray(3){base[it]+error[it]+bias[it]+drift[it]*(elapsed/1000.0)}
                require(observed.all(Double::isFinite)&&velocity.all(Double::isFinite))
                val quality=qualityAt(i);val age=correctionAgeAt(i)
                require(quality in 0..8&&(age==null||age.isFinite()&&age>=0))
                val p=if(quality==0)null else frame.toGeodetic(observed[0],observed[1],observed[2])
                val speed=hypot(velocity[0],velocity[1]);require(speed.isFinite())
                val course=if(speed==0.0)null else (Math.toDegrees(atan2(velocity[0],velocity[1]))+360)%360
                yield(SyntheticEpoch(start.plusMillis(elapsed),p?.latDeg,p?.lonDeg,p?.heightM,
                    quality,age,if(p==null)null else speed,if(p==null)null else course))
            }
        }
    }
}

// Correlation-space Cholesky handles singular and differently scaled covariance axes.
// A materially inconsistent pivot is rejected; no random noise is silently added.
private fun gaussianFactor(c:CartesianCovariance):DoubleArray {
    val sd=doubleArrayOf(sqrt(c.xx),sqrt(c.yy),sqrt(c.zz))
    val m=c.matrix()
    val l=DoubleArray(9)
    for(i in 0..2)for(j in 0..i){
        val v=if(sd[i]==0.0||sd[j]==0.0)0.0 else (m[3*i+j]/sd[i]/sd[j]).coerceIn(-1.0,1.0)
        val d=v-(0 until j).sumOf{k->l[3*i+k]*l[3*j+k]}
        if(i==j){require(d>=-1e-12){"Noise covariance is not PSD"};l[3*i+j]=sqrt(max(0.0,d))}
        else if(l[3*j+j]==0.0){require(abs(d)<=1e-12){"Inconsistent singular noise covariance"}}
        else l[3*i+j]=d/l[3*j+j]
    }
    return DoubleArray(9){i->sd[i/3]*l[i]}.also{require(it.all(Double::isFinite))}
}
