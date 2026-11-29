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
 * No transformation-model or epoch uncertainty is inferred. Model errors must be supplied separately.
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

    /** Fixed datum and epoch, input covariance ENU at source, output ENU at transformed point.
     * Ellipsoids must match the two frames. No automatic beta opt-in or transformation fallback.
     */
    public fun datum(source:GeodeticDatum,target:GeodeticDatum,position:GeodeticPosition,
        epochYear:Double,sourceEllipsoid:Ellipsoid,targetEllipsoid:Ellipsoid,
        covariance:CartesianCovariance,frames:FrameTransformationRegistry=FrameTransformationRegistry.DEFAULT,
        stepM:Double=0.5):CartesianCovariance {
        val epoch=CoordinateEpoch(epochYear)
        val p=source.transformTo(target,position,epoch,frames)
        val output=LocalEnu(p.latDeg,p.lonDeg,p.heightM,targetEllipsoid)
        return covariance.transform(jacobian(position,sourceEllipsoid,stepM){q->
            val r=source.transformTo(target,q,epoch,frames)
            output.toEnu(r.latDeg,r.lonDeg,r.heightM)
        })
    }

    /** Fixed projection, same datum and ellipsoid; output axes easting/northing/ellipsoidal height.
     * Caller must ensure the position and perturbations are in the projection's valid domain.
     * Never auto-switches UTM zones. Height remains ellipsoidal.
     */
    public fun projected(position:GeodeticPosition,ellipsoid:Ellipsoid,projection:SpcsProjection,
        covariance:CartesianCovariance,stepM:Double=0.5):CartesianCovariance =
        covariance.transform(jacobian(position,ellipsoid,stepM){q->
            val (e,n)=projection.forward(q.latDeg,q.lonDeg)
            doubleArrayOf(e,n,q.heightM)
        })

    /** ENU covariance with height replaced by H=h-N; requires explicit independent model sigma.
     * The position must already be in the geoid's frame. Missing grid data returns null, never a
     * zero uncertainty or a fallback model. Static geoid lookup only; time-dependent models
     * require the separate generic Jacobian path at a fixed epoch.
     */
    public fun orthometric(position:GeodeticPosition,ellipsoid:Ellipsoid,model:GeoidModel,
        covariance:CartesianCovariance,modelSigmaM:Double,stepM:Double=0.5):CartesianCovariance? {
        require(modelSigmaM.isFinite()&&modelSigmaM>=0)
        require(model.info.referenceEpoch==null){"Use epoch-specific Jacobian for time-dependent geoid"}
        if(model.undulation(position.latDeg,position.lonDeg) !is GeoidResult.Value)return null
        val origin=LocalEnu(position.latDeg,position.lonDeg,position.heightM,ellipsoid)
        val j=try{jacobian(position,ellipsoid,stepM){q->
            val n=model.undulation(q.latDeg,q.lonDeg) as? GeoidResult.Value ?: throw MissingGrid()
            val p=origin.toEnu(q.latDeg,q.lonDeg,q.heightM)
            doubleArrayOf(p[0],p[1],q.heightM-n.undulationM)
        }}catch(_:MissingGrid){return null}
        val c=covariance.transform(j)
        return CartesianCovariance(c.xx,c.yy,c.zz+modelSigmaM*modelSigmaM,c.xy,c.xz,c.yz)
    }
    private class MissingGrid:RuntimeException()

    /** First-order derivative in row-major output metres per input local ENU metre.
     * The callback must represent one continuous operation in fixed frames, without fallback.
     * Evaluates the center and +/- step on each input axis.
     */
    public fun jacobian(position:GeodeticPosition,ellipsoid:Ellipsoid,stepM:Double,
        operation:(GeodeticPosition)->DoubleArray):DoubleArray {
        require(position.latDeg in -90.0..90.0&&position.lonDeg in -180.0..180.0&&position.heightM.isFinite())
        require(stepM.isFinite()&&stepM in 0.001..100.0)
        val f=LocalEnu(position.latDeg,position.lonDeg,position.heightM,ellipsoid)
        fun eval(p:GeodeticPosition):DoubleArray=operation(p).also{require(it.size==3&&it.all(Double::isFinite))}.copyOf()
        eval(position)
        val j=DoubleArray(9)
        for(i in 0..2){
            val d=DoubleArray(3);d[i]=stepM
            val a=eval(f.toGeodetic(d[0],d[1],d[2]))
            val b=eval(f.toGeodetic(-d[0],-d[1],-d[2]))
            for(k in 0..2)j[k*3+i]=(a[k]-b[k])/(2*stepM)
        }
        require(j.all(Double::isFinite))
        return j
    }
}
