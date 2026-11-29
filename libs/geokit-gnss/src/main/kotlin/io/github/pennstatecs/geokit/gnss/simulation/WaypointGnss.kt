package io.github.pennstatecs.geokit.gnss.simulation

import io.github.pennstatecs.geokit.local.LocalEnu
import io.github.pennstatecs.geokit.accuracy.CartesianCovariance
import java.time.Instant
import java.util.Random
import kotlin.math.*

/** A timed waypoint in the scenario's local ENU metre frame. Time is relative to scenario start.
 * Also used for bias steps and transient outliers, where (east, north, up) is an offset in metres.
 */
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

/** A scheduled local-frame waypoint scenario. Waypoints are interpolated linearly in the origin's ENU frame.
 * At an epoch exactly on an internal waypoint the reported velocity is the outgoing segment's (a direction change
 * is instantaneous); at and after the last waypoint the truth is stationary with zero velocity and no course.
 *
 * Observed position = truth + random error + drift·t + persistent bias steps (+ a transient outlier at its epoch).
 * Speed and course always describe the truth velocity: noise, drift, bias steps and outliers never change them.
 * The random error is a stationary first-order Gauss–Markov process
 * e[k] = α e[k−1] + √(1−α²) L z[k], α = exp(−Δt/τ), L Lᵀ = stationary covariance, e[0] = L z[0];
 * it is independently seeded on each iteration and evolves during outages (quality 0), as do drift and steps.
 * Successive draws consume exactly three `java.util.Random.nextGaussian` values per epoch. For independent
 * realisations use well-mixed seeds (e.g. from `java.util.SplittableRandom`): `java.util.Random` seeds that differ by
 * small amounts give correlated first draws.
 *
 * Supported domain: the route is a straight-segment path in the origin's tangent plane, so away from the origin the
 * ellipsoidal height differs from heightM + up by about (e² + n²)/(2R) (≈ 7.8 cm at 1 km) and the course is measured
 * from the origin's north, not the meridian through the current position; the difference (meridian convergence) is
 * about e·tan(latitude)/R radians — under the 0.005° RMC course resolution for |e| ≤ 550 m / tan(latitude)
 * (≈ 550 m at 45°, ≈ 100 m at 80°). Not defined at the poles (no north). No receiver accuracy or satellite physics is
 * inferred. Never activates a live provider. Callbacks must be deterministic for repeatable results.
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

    /** [epochs] as an eagerly evaluated, unmodifiable list (for Java callers). */
    public fun epochList(start:Instant,count:Int,intervalMs:Long,qualityAt:(Int)->Int,
        correctionAgeAt:(Int)->Double?):List<SyntheticEpoch> =
        java.util.Collections.unmodifiableList(epochs(start,count,intervalMs,qualityAt,correctionAgeAt).toList())

    /** Optional persistent bias steps, a cross-axis covariance of the stationary noise (replaces the independent
     * sigmas of the noise model; its correlation time and drift still apply) and transient outliers.
     *
     * - Bias steps are cumulative, persistent offsets that apply at and after their elapsed time (the first epoch at
     *   or after it), including during outages. Strictly increasing times.
     * - A transient outlier is an offset added to the one epoch at exactly its elapsed time and to no other; its time
     *   must be one of the generated epochs (a multiple of [intervalMs] below count·intervalMs). Strictly increasing.
     * - The covariance is factorised once (pivoted Cholesky in correlation space). Rank-deficient and zero-variance
     *   axes are supported; a residual below 1e-12 of an axis variance is treated as zero (variance is never added),
     *   and a covariance that is materially indefinite at that tolerance is rejected.
     * Caller-owned lists are copied when this is called; the scenario is unaffected by later changes to them.
     * Invalid arguments, including an epoch time outside [Instant]'s range, fail here rather than during iteration.
     */
    @JvmOverloads
    public fun epochsWithErrors(start:Instant,count:Int,intervalMs:Long,qualityAt:(Int)->Int,
        correctionAgeAt:(Int)->Double?,biasSteps:List<GnssWaypoint>,covariance:CartesianCovariance?,
        transientOutliers:List<GnssWaypoint> = emptyList()):Sequence<SyntheticEpoch> {
        validateTimeline(start,count,intervalMs)
        val steps=biasSteps.toList()
        require(steps.zipWithNext().all{(a,b)->a.elapsedMs<b.elapsedMs})
        val outliers=transientOutliers.toList()
        require(outliers.zipWithNext().all{(a,b)->a.elapsedMs<b.elapsedMs})
        require(outliers.all{it.elapsedMs%intervalMs==0L&&it.elapsedMs/intervalMs<count}){
            "Transient outliers must fall on generated epochs"}
        val process=GaussMarkovProcess.Spec(noise,covariance,intervalMs)
        val frame=LocalEnu(latitudeDeg,longitudeDeg,heightM)
        val drift=doubleArrayOf(noise.eastDriftMps,noise.northDriftMps,noise.upDriftMps)
        fun vector(p:GnssWaypoint)=doubleArrayOf(p.eastM,p.northM,p.upM)
        return sequence {
            val errors=GaussMarkovProcess(process,seed)
            val bias=DoubleArray(3)
            var nextStep=0
            var nextOutlier=0
            var segment=0
            for(i in 0 until count){
                val elapsed=intervalMs*i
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
                val error=errors.next()
                while(nextStep<steps.size&&steps[nextStep].elapsedMs<=elapsed){
                    val step=vector(steps[nextStep++]);for(k in 0..2)bias[k]+=step[k]
                }
                val outlier=if(nextOutlier<outliers.size&&outliers[nextOutlier].elapsedMs==elapsed)
                    vector(outliers[nextOutlier++]) else DoubleArray(3)
                val observed=DoubleArray(3){base[it]+error[it]+bias[it]+drift[it]*(elapsed/1000.0)+outlier[it]}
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

    /** [epochsWithErrors] as an eagerly evaluated, unmodifiable list (for Java callers). */
    @JvmOverloads
    public fun epochList(start:Instant,count:Int,intervalMs:Long,qualityAt:(Int)->Int,
        correctionAgeAt:(Int)->Double?,biasSteps:List<GnssWaypoint>,covariance:CartesianCovariance?,
        transientOutliers:List<GnssWaypoint> = emptyList()):List<SyntheticEpoch> =
        java.util.Collections.unmodifiableList(epochsWithErrors(start,count,intervalMs,qualityAt,correctionAgeAt,
            biasSteps,covariance,transientOutliers).toList())
}

/** Eager check that every epoch time (start + i·interval, i < count) is representable. */
internal fun validateTimeline(start:Instant,count:Int,intervalMs:Long) {
    require(count>=0&&intervalMs>0)
    if(count==0)return
    val last=runCatching{Math.multiplyExact(intervalMs,(count-1).toLong())}.getOrNull()
    require(last!=null){"Epoch time overflows"}
    require(runCatching{start.plusMillis(last)}.isSuccess){"Epoch time outside the Instant range"}
}

/** Stationary first-order Gauss–Markov ENU error (see [WaypointGnss]). Not thread-safe; one per iteration. */
internal class GaussMarkovProcess(private val spec:Spec,seed:Long) {
    internal class Spec(noise:GnssNoiseModel,covariance:CartesianCovariance?,intervalMs:Long) {
        val sigma=doubleArrayOf(noise.eastSigmaM,noise.northSigmaM,noise.upSigmaM)
        val factor:DoubleArray?=covariance?.let{gaussianFactor(it)}
        private val dt=intervalMs/1000.0
        val alpha:Double=if(noise.correlationTimeS==0.0)0.0 else exp(-dt/noise.correlationTimeS)
        // √(1−α²) as √(−expm1(−2Δt/τ)): no cancellation when τ ≫ Δt.
        val innovation:Double=if(noise.correlationTimeS==0.0)1.0 else sqrt(-Math.expm1(-2*dt/noise.correlationTimeS))
    }
    private val rng=Random(seed)
    private var error:DoubleArray?=null
    private fun draw():DoubleArray {
        val z=DoubleArray(3){rng.nextGaussian()}
        val f=spec.factor
        return if(f==null) DoubleArray(3){z[it]*spec.sigma[it]} else
            DoubleArray(3){i->(0..2).sumOf{j->f[3*i+j]*z[j]}}
    }
    /** The next epoch's error (fresh array); the first call is a stationary draw. */
    fun next():DoubleArray {
        val previous=error
        val e=if(previous==null)draw() else {
            val z=draw();DoubleArray(3){k->spec.alpha*previous[k]+spec.innovation*z[k]}
        }
        error=e
        return e.copyOf()
    }
}

private const val FACTOR_TOLERANCE=1e-12

/** Row-major F with F Fᵀ = c (to FACTOR_TOLERANCE in correlation space). Diagonally pivoted outer-product Cholesky
 * of the correlation matrix, so every multiplier is bounded by its pivot and small pivots are never divided into
 * larger residuals (the unpivoted version falsely rejected valid rank-deficient matrices). Once the largest remaining
 * residual variance is ≤ FACTOR_TOLERANCE the rest is treated as zero; a residual variance below −FACTOR_TOLERANCE,
 * or a residual covariance above it, is rejected. No variance is ever added.
 */
internal fun gaussianFactor(c:CartesianCovariance):DoubleArray {
    val sd=doubleArrayOf(sqrt(c.xx),sqrt(c.yy),sqrt(c.zz))
    val m=c.matrix()
    val s=DoubleArray(9){k->
        val i=k/3;val j=k%3
        when{
            sd[i]==0.0||sd[j]==0.0->0.0
            i==j->1.0
            else->(m[k]/sd[i]/sd[j]).coerceIn(-1.0,1.0)
        }
    }
    val l=DoubleArray(9)
    val used=BooleanArray(3)
    for(k in 0..2){
        var p=-1
        for(i in 0..2)if(!used[i]&&(p<0||s[4*i]>s[4*p]))p=i
        val d=s[4*p]
        if(d<=FACTOR_TOLERANCE){
            for(i in 0..2)if(!used[i]){
                require(s[4*i]>=-FACTOR_TOLERANCE){"Noise covariance is not PSD"}
                for(j in 0..2)if(j!=i&&!used[j])
                    require(abs(s[3*i+j])<=FACTOR_TOLERANCE){"Inconsistent singular noise covariance"}
            }
            break
        }
        used[p]=true
        val r=sqrt(d)
        for(i in 0..2)l[3*i+k]=when{i==p->r;used[i]->0.0;else->s[3*i+p]/r}
        for(i in 0..2)if(!used[i])for(j in 0..2)if(!used[j])s[3*i+j]-=l[3*i+k]*l[3*j+k]
    }
    return DoubleArray(9){i->sd[i/3]*l[i]}.also{require(it.all(Double::isFinite))}
}
