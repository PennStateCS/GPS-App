package io.github.pennstatecs.geokit.gnss.simulation

import io.github.pennstatecs.geokit.local.LocalEnu
import io.github.pennstatecs.geokit.gnss.nmea.NmeaWriter
import java.time.Instant
import java.util.Random
import kotlin.math.*

/** One synthetic epoch, never a physical receiver measurement. Quality 0 has no position.
 * Noise sigmas are scenario inputs, not receiver-reported accuracy.
 */
public class SyntheticEpoch internal constructor(public val time:Instant,public val latitudeDeg:Double?,
    public val longitudeDeg:Double?,public val ellipsoidalHeightM:Double?,public val quality:Int,
    public val correctionAgeS:Double?,public val speedMps:Double?,public val courseDeg:Double?) {
    /** Requires an explicit synthetic geoid separation to generate GGA MSL heights. */
    public fun nmea(geoidSeparationM:Double?,satellites:Int?,hdop:Double?):List<String> {
        require(geoidSeparationM==null||geoidSeparationM.isFinite())
        val g=if(quality==0)null else geoidSeparationM
        val msl=if(g==null)null else ellipsoidalHeightM?.minus(g)
        return listOf(NmeaWriter.gga(time,latitudeDeg,longitudeDeg,quality,satellites,hdop,msl,g,correctionAgeS),
            NmeaWriter.rmc(time,latitudeDeg,longitudeDeg,quality!=0,speedMps,courseDeg))
    }
}

/** Deterministic stationary or constant-velocity local ENU trajectory.
 * Independent Gaussian noise per axis (no temporal correlation), generated from a fresh seeded RNG for each
 * iteration; three `nextGaussian` values per epoch, also during quality-0 epochs.
 * Quality/correction age callbacks permit RTK degradation and correction outages.
 * Returns a lazy sequence; no wall-clock sleeping, live provider, or automatic replay activation.
 * Speed is horizontal and course is clockwise from the origin's north; both describe the truth velocity, not noise.
 * This is a local tangent-plane scenario, not a satellite or atmospheric simulator: the supported domain and the
 * meridian-convergence and height-curvature approximations are those documented on [WaypointGnss].
 * Invalid arguments, including an epoch time outside [Instant]'s range, fail when this is called.
 */
public class SyntheticGnss(
    private val latitudeDeg:Double,private val longitudeDeg:Double,private val heightM:Double,
    private val seed:Long
) {
    init {require(latitudeDeg in -90.0..90.0&&longitudeDeg in -180.0..180.0&&heightM.isFinite())}
    public fun epochs(start:Instant,count:Int,intervalMs:Long,eastVelocityMps:Double,northVelocityMps:Double,
        upVelocityMps:Double,eastSigmaM:Double,northSigmaM:Double,upSigmaM:Double,
        qualityAt:(Int)->Int,correctionAgeAt:(Int)->Double?):Sequence<SyntheticEpoch> {
        validateTimeline(start,count,intervalMs)
        require(listOf(eastVelocityMps,northVelocityMps,upVelocityMps).all(Double::isFinite))
        require(listOf(eastSigmaM,northSigmaM,upSigmaM).all{it.isFinite()&&it>=0})
        val frame=LocalEnu(latitudeDeg,longitudeDeg,heightM)
        val speed=hypot(eastVelocityMps,northVelocityMps)
        require(speed.isFinite())
        val course=if(speed==0.0)null else (Math.toDegrees(atan2(eastVelocityMps,northVelocityMps))+360)%360
        return sequence {
            val rng=Random(seed)
            for(i in 0 until count){
                val elapsed=Math.multiplyExact(intervalMs,i.toLong())
                val seconds=elapsed/1000.0
                val e=eastVelocityMps*seconds+rng.nextGaussian()*eastSigmaM
                val n=northVelocityMps*seconds+rng.nextGaussian()*northSigmaM
                val u=upVelocityMps*seconds+rng.nextGaussian()*upSigmaM
                require(listOf(e,n,u).all(Double::isFinite))
                val quality=qualityAt(i);val age=correctionAgeAt(i)
                require(quality in 0..8 && (age==null||age.isFinite()&&age>=0))
                val p=if(quality==0)null else frame.toGeodetic(e,n,u)
                yield(SyntheticEpoch(start.plusMillis(elapsed),p?.latDeg,p?.lonDeg,p?.heightM,
                    quality,age,if(p==null)null else speed,if(p==null)null else course))
            }
        }
    }

    /** [epochs] as an eagerly evaluated, unmodifiable list (for Java callers). */
    public fun epochList(start:Instant,count:Int,intervalMs:Long,eastVelocityMps:Double,northVelocityMps:Double,
        upVelocityMps:Double,eastSigmaM:Double,northSigmaM:Double,upSigmaM:Double,
        qualityAt:(Int)->Int,correctionAgeAt:(Int)->Double?):List<SyntheticEpoch> =
        java.util.Collections.unmodifiableList(epochs(start,count,intervalMs,eastVelocityMps,northVelocityMps,
            upVelocityMps,eastSigmaM,northSigmaM,upSigmaM,qualityAt,correctionAgeAt).toList())
}
