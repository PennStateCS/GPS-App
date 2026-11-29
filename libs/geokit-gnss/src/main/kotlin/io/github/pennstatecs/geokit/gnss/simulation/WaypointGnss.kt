package io.github.pennstatecs.geokit.gnss.simulation

import io.github.pennstatecs.geokit.local.LocalEnu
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
        require(count>=0&&intervalMs>0)
        val dt=intervalMs/1000.0
        val alpha=if(noise.correlationTimeS==0.0)0.0 else exp(-dt/noise.correlationTimeS)
        val innovation=if(noise.correlationTimeS==0.0)1.0 else sqrt(-Math.expm1(-2*dt/noise.correlationTimeS))
        val frame=LocalEnu(latitudeDeg,longitudeDeg,heightM)
        val sigma=doubleArrayOf(noise.eastSigmaM,noise.northSigmaM,noise.upSigmaM)
        val drift=doubleArrayOf(noise.eastDriftMps,noise.northDriftMps,noise.upDriftMps)
        fun vector(p:GnssWaypoint)=doubleArrayOf(p.eastM,p.northM,p.upM)
        return sequence {
            val rng=Random(seed)
            val error=DoubleArray(3){rng.nextGaussian()*sigma[it]}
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
                if(i>0)for(k in 0..2)error[k]=alpha*error[k]+innovation*sigma[k]*rng.nextGaussian()
                val observed=DoubleArray(3){base[it]+error[it]+drift[it]*(elapsed/1000.0)}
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
