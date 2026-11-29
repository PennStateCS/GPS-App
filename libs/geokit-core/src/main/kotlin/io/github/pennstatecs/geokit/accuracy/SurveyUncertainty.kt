package io.github.pennstatecs.geokit.accuracy

import io.github.pennstatecs.geokit.convert.GeodeticDatum
import io.github.pennstatecs.geokit.convert.transformTo
import io.github.pennstatecs.geokit.datum.CoordinateEpoch
import io.github.pennstatecs.geokit.datum.FrameTransformationRegistry
import io.github.pennstatecs.geokit.ellipsoid.Ellipsoid
import io.github.pennstatecs.geokit.ellipsoid.GeodeticPosition
import io.github.pennstatecs.geokit.local.LocalEnu
import io.github.pennstatecs.geokit.projection.SpcsProjection
import io.github.pennstatecs.geokit.geoid.GeoidModel
import io.github.pennstatecs.geokit.geoid.GeoidResult
import kotlin.math.*

/** First-order covariance propagation using central differences in local Cartesian metres.
 *
 * Frames are explicit in every function: the input covariance is in the local east/north/up frame (m²) at the input
 * position on the stated ellipsoid; the output axes are stated per function. Nothing converts a datum implicitly: the
 * caller states the source and target, and a projection or geoid is applied as given.
 *
 * Numerical derivatives use ±[stepM] on each input axis and are rejected (IllegalArgumentException) when the operation is
 * not smooth over that step — a projection zone or hemisphere jump, the antimeridian handled as a jump, a model or tile
 * boundary — or when a perturbed position is outside the operation's domain. Model / transformation uncertainty is never
 * inferred: datum transformations require an explicit model covariance, geoid heights an explicit model sigma.
 */
public object SurveyUncertainty {
    /** Independent covariance contributions in the same frame. */
    public fun independentSum(a:CartesianCovariance,b:CartesianCovariance):CartesianCovariance =
        CartesianCovariance(a.xx+b.xx,a.yy+b.yy,a.zz+b.zz,a.xy+b.xy,a.xz+b.xz,a.yz+b.yz)

    /** Difference covariance, including a supplied row-major cross covariance Cov(A,B).
     * A null cross covariance explicitly asserts independence.
     */
    public fun difference(a:CartesianCovariance,b:CartesianCovariance,cross:DoubleArray?):CartesianCovariance {
        if(cross==null)return independentSum(a,b)
        require(cross.size==9&&cross.all(Double::isFinite))
        // Validate the joint covariance using a normalized, pivoted PSD elimination.
        val aa=a.matrix();val bb=b.matrix()
        val joint=Array(6){i->DoubleArray(6){j->when{
            i<3&&j<3->aa[i*3+j]
            i>=3&&j>=3->bb[(i-3)*3+j-3]
            i<3->cross[i*3+j-3]
            else->cross[j*3+i-3]
        }}}
        val d=DoubleArray(6){sqrt(joint[it][it])}
        for(i in 0..5)for(j in 0..5){
            if(d[i]==0.0||d[j]==0.0)require(joint[i][j]==0.0)
            joint[i][j]=if(d[i]==0.0||d[j]==0.0)0.0 else joint[i][j]/d[i]/d[j]
            require(joint[i][j].isFinite()&&abs(joint[i][j])<=1+1e-12)
        }
        for(k in 0..5){
            val p=(k..5).maxBy{joint[it][it]}
            if(p!=k){val tmp=joint[k];joint[k]=joint[p];joint[p]=tmp
                for(row in joint){val v=row[k];row[k]=row[p];row[p]=v}}
            val pivot=joint[k][k]
            require(pivot>=-1e-12){"Invalid joint covariance"}
            if(pivot<=1e-12){require((k..5).all{i->(k..5).all{j->abs(joint[i][j])<=1e-10}});break}
            for(i in k+1..5)for(j in k+1..5)joint[i][j]-=joint[i][k]*joint[k][j]/pivot
        }
        fun value(i:Int,j:Int)=aa[3*i+j]+bb[3*i+j]-cross[3*i+j]-cross[3*j+i]
        return CartesianCovariance(max(0.0,value(0,0)),max(0.0,value(1,1)),max(0.0,value(2,2)),value(0,1),value(0,2),value(1,2))
    }

    /** Datum transformation [source] → [target] at a fixed [epochYear].
     *
     * Input: [covariance] in local ENU (m²) at [position] (source datum, source frame's ellipsoid). Output: local ENU (m²)
     * at the transformed point on the target frame's ellipsoid, as J C Jᵀ + [modelCovarianceEnu]. The ellipsoids come
     * from the datums ([GeodeticDatum.frame]), so they cannot disagree with them. [modelCovarianceEnu] is the
     * transformation's own uncertainty (e.g. the published accuracy of the Helmert parameters or of the frame
     * realisation) in output ENU; GeoKit does not know it and never assumes zero — pass a zero covariance only to assert an
     * error-free transformation. Identity (source == target) still adds the model term. No beta opt-in or fallback.
     */
    public fun datum(source:GeodeticDatum,target:GeodeticDatum,position:GeodeticPosition,epochYear:Double,
        covariance:CartesianCovariance,modelCovarianceEnu:CartesianCovariance,
        frames:FrameTransformationRegistry=FrameTransformationRegistry.DEFAULT,stepM:Double=0.5):CartesianCovariance {
        val epoch=CoordinateEpoch(epochYear)
        val p=source.transformTo(target,position,epoch,frames)
        val output=LocalEnu(p.latDeg,p.lonDeg,p.heightM,target.frame.ellipsoid)
        val propagated=covariance.transform(jacobian(position,source.frame.ellipsoid,stepM){q->
            val r=source.transformTo(target,q,epoch,frames)
            output.toEnu(r.latDeg,r.lonDeg,r.heightM)
        })
        return independentSum(propagated,modelCovarianceEnu)
    }

    /** Map projection with a fixed definition (zone, hemisphere and parameters never change while differentiating).
     *
     * Input: [covariance] in local ENU (m²) at [position], which must already be in the projection's datum, on
     * [ellipsoid] = the projection's ellipsoid (GRS80 / NAD83(2011) for [SpcsProjection] zones, WGS84 for
     * `Utm.projection(zone, hemisphere)`). Output axes: grid easting, grid northing, ellipsoidal height (m²) — grid axes
     * are not ENU: the result includes the point scale factor and the meridian convergence. A step that crosses a
     * discontinuity of the projection is rejected rather than differentiated. Height remains ellipsoidal.
     */
    public fun projected(position:GeodeticPosition,ellipsoid:Ellipsoid,projection:SpcsProjection,
        covariance:CartesianCovariance,stepM:Double=0.5):CartesianCovariance =
        covariance.transform(jacobian(position,ellipsoid,stepM){q->
            val (e,n)=projection.forward(q.latDeg,q.lonDeg)
            doubleArrayOf(e,n,q.heightM)
        })

    /** Orthometric height H = h − N(φ, λ).
     *
     * Input: [covariance] in local ENU (m²) at [position], already in the geoid model's frame, on [ellipsoid]. Output axes:
     * east, north, orthometric height in the model's vertical datum (`GeoidResult.Value.verticalDatum` at [position])
     * (m²). The height variance is σh² + g C gᵀ − cross terms (g = horizontal geoid gradient from the model's
     * interpolation) plus [modelSigmaM]², the geoid model's own uncertainty, which the caller must state: agreement of the
     * interpolation with a reference says nothing about how well the model represents the true geoid.
     * Null — never a zero uncertainty or another model — when the model has no value at the position or at any perturbed
     * position, or when a perturbed lookup comes from a different model or vertical datum (a model boundary). Static
     * geoid lookup only; time-dependent models require the generic Jacobian path at a fixed epoch.
     */
    public fun orthometric(position:GeodeticPosition,ellipsoid:Ellipsoid,model:GeoidModel,
        covariance:CartesianCovariance,modelSigmaM:Double,stepM:Double=0.5):CartesianCovariance? {
        require(modelSigmaM.isFinite()&&modelSigmaM>=0)
        require(model.info.referenceEpoch==null){"Use epoch-specific Jacobian for time-dependent geoid"}
        val centre=model.undulation(position.latDeg,position.lonDeg) as? GeoidResult.Value ?: return null
        val origin=LocalEnu(position.latDeg,position.lonDeg,position.heightM,ellipsoid)
        val j=try{jacobian(position,ellipsoid,stepM){q->
            val n=model.undulation(q.latDeg,q.lonDeg) as? GeoidResult.Value ?: throw MissingGrid()
            if(n.model!=centre.model||n.verticalDatum!=centre.verticalDatum)throw MissingGrid()
            val p=origin.toEnu(q.latDeg,q.lonDeg,q.heightM)
            doubleArrayOf(p[0],p[1],q.heightM-n.undulationM)
        }}catch(_:MissingGrid){return null}
        val c=covariance.transform(j)
        return CartesianCovariance(c.xx,c.yy,c.zz+modelSigmaM*modelSigmaM,c.xy,c.xz,c.yz)
    }
    private class MissingGrid:RuntimeException()
    private const val SMOOTHNESS=1e-3

    /** First-order derivative, row-major: output units per input local ENU metre at [position] on [ellipsoid].
     * The callback must represent one continuous operation in fixed frames, without fallback. Evaluates the centre and
     * ±[stepM] (0.001–100 m) on each input axis; the central difference is returned. If the forward and backward
     * one-sided derivatives disagree by more than 1e-3·(1 + |derivative|) — a jump of more than ~0.5 mm over a 0.5 m
     * step — the operation is not smooth there (zone, hemisphere, antimeridian, tile or model boundary) and the call is
     * rejected with IllegalArgumentException instead of returning a derivative across the discontinuity.
     */
    public fun jacobian(position:GeodeticPosition,ellipsoid:Ellipsoid,stepM:Double,
        operation:(GeodeticPosition)->DoubleArray):DoubleArray {
        require(position.latDeg in -90.0..90.0&&position.lonDeg in -180.0..180.0&&position.heightM.isFinite())
        require(stepM.isFinite()&&stepM in 0.001..100.0)
        val f=LocalEnu(position.latDeg,position.lonDeg,position.heightM,ellipsoid)
        fun eval(p:GeodeticPosition):DoubleArray=operation(p).also{require(it.size==3&&it.all(Double::isFinite))}.copyOf()
        val c=eval(position)
        val j=DoubleArray(9)
        for(i in 0..2){
            val d=DoubleArray(3);d[i]=stepM
            val a=eval(f.toGeodetic(d[0],d[1],d[2]))
            val b=eval(f.toGeodetic(-d[0],-d[1],-d[2]))
            for(k in 0..2){
                val central=(a[k]-b[k])/(2*stepM)
                val forward=(a[k]-c[k])/stepM; val backward=(c[k]-b[k])/stepM
                require(abs(forward-backward)<=SMOOTHNESS*(1+abs(central))){
                    "Operation is not smooth over ±$stepM m on input axis $i (output $k): forward $forward, backward " +
                        "$backward — a zone, hemisphere, antimeridian or model boundary?"
                }
                j[k*3+i]=central
            }
        }
        require(j.all(Double::isFinite))
        return j
    }
}
