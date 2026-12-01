package io.github.pennstatecs.geokit.ar.calibration

import io.github.pennstatecs.geokit.accuracy.CartesianCovariance
import io.github.pennstatecs.geokit.accuracy.confidenceEllipsoid
import io.github.pennstatecs.geokit.stats.WeightedLeastSquares
import kotlin.math.*

/** Proper rigid 3D source-to-target transform in Cartesian metres. Rotation is row-major,
 * orthonormal, determinant +1. No reflection or scale adjustment.
 */
public class RigidTransform3D(rotation:DoubleArray,public val translation:CalibrationPoint) {
    private val r=rotation.copyOf()
    init {
        require(r.size==9&&r.all(Double::isFinite))
        for(i in 0..2)for(j in 0..2)
            require(abs((0..2).sumOf{r[i*3+it]*r[j*3+it]}-(if(i==j)1.0 else 0.0))<1e-10)
        val det=r[0]*(r[4]*r[8]-r[5]*r[7])-r[1]*(r[3]*r[8]-r[5]*r[6])+r[2]*(r[3]*r[7]-r[4]*r[6])
        require(abs(det-1)<1e-10)
    }
    public fun rotation():DoubleArray=r.copyOf()
    public fun apply(p:CalibrationPoint):CalibrationPoint {
        val v=doubleArrayOf(p.eastM,p.northM,p.upM)
        fun dot(i:Int)=(0..2).sumOf{r[i*3+it]*v[it]}
        return CalibrationPoint(dot(0)+translation.eastM,dot(1)+translation.northM,dot(2)+translation.upM)
    }
    public fun inverse(p:CalibrationPoint):CalibrationPoint {
        val v=doubleArrayOf(p.eastM-translation.eastM,p.northM-translation.northM,p.upM-translation.upM)
        fun dot(i:Int)=(0..2).sumOf{r[it*3+i]*v[it]}
        return CalibrationPoint(dot(0),dot(1),dot(2))
    }
}

/** A rigid-body calibration fit: the estimated [RigidTransform3D] and the fit [ResidualReport]. */
public class RigidCalibrationFit internal constructor(public val transform:RigidTransform3D,public val fitResiduals:ResidualReport)

/** Weighted Horn quaternion alignment. Requires three non-collinear controls;
 * a planar but non-collinear arrangement is sufficient. All controls must be in
 * compatible right-handed Cartesian metre frames. No ARCore integration.
 */
public object RigidCalibration {
    /** Rejects geometry that cannot determine a rotation with [InsufficientControlGeometryException]: fewer than three
     * controls, coincident controls, controls that are collinear in the weighted geometry (the second principal RMS
     * spread of the weighted scatter is below 1e-10 of the first, so a control with a negligible weight cannot make a
     * line "non-collinear"), or an ambiguous optimum (the two largest eigenvalues of Horn's matrix coincide, e.g. a
     * target mirroring a symmetric source). Planar, non-collinear controls are sufficient.
     */
    public fun fit(points:List<ControlPoint>):RigidCalibrationFit {
        requireGeometry(points.size>=3) { "Rigid fit needs at least three controls" }
        val w=weights(points);val total=w.sum()
        fun vector(p:CalibrationPoint)=doubleArrayOf(p.eastM,p.northM,p.upM)
        fun centered(get:(ControlPoint)->CalibrationPoint):Pair<DoubleArray,List<DoubleArray>> {
            val o=vector(get(points.first()))
            val offsets=points.map{p->val v=vector(get(p));DoubleArray(3){v[it]-o[it]}}
            val mean=DoubleArray(3){k->offsets.indices.sumOf{w[it]/total*offsets[it][k]}}
            return DoubleArray(3){o[it]+mean[it]} to offsets.map{v->DoubleArray(3){v[it]-mean[it]}}
        }
        val (ac,a)=centered{it.source};val (bc,b)=centered{it.target}
        fun normalize(v:List<DoubleArray>):List<DoubleArray> {
            val scale=v.maxOf{p->hypot(hypot(p[0],p[1]),p[2])}
            require(scale.isFinite()){"Control coordinates overflow"}
            requireGeometry(scale>0){"Coincident control points"}
            val u=v.map{p->DoubleArray(3){p[it]/scale}}
            // Weighted scatter of the normalised, centred controls; its principal spreads come from geokit-core's
            // validated symmetric eigensolver.
            fun m(i:Int,j:Int)=u.indices.sumOf{w[it]/total*u[it][i]*u[it][j]}
            val axes=CartesianCovariance(m(0,0),m(1,1),m(2,2),m(0,1),m(0,2),m(1,2)).confidenceEllipsoid(0.5).semiAxesM()
            requireGeometry(axes[0]>0&&axes[1]>1e-10*axes[0]){"Collinear or nearly collinear controls"}
            return u
        }
        val x=normalize(a);val y=normalize(b)
        val s=DoubleArray(9){k->x.indices.sumOf{w[it]/total*x[it][k/3]*y[it][k%3]}}
        val (xx,xy,xz)=s
        val yx=s[3];val yy=s[4];val yz=s[5];val zx=s[6];val zy=s[7];val zz=s[8]
        val n=doubleArrayOf(xx+yy+zz,yz-zy,zx-xz,xy-yx,
            yz-zy,xx-yy-zz,xy+yx,zx+xz,
            zx-xz,xy+yx,-xx+yy-zz,yz+zy,
            xy-yx,zx+xz,yz+zy,-xx-yy+zz)
        val q=largestEigenvector(n)
        val h=q[0];val i=q[1];val j=q[2];val k=q[3]
        val r=doubleArrayOf(1-2*(j*j+k*k),2*(i*j-h*k),2*(i*k+h*j),
            2*(i*j+h*k),1-2*(i*i+k*k),2*(j*k-h*i),
            2*(i*k-h*j),2*(j*k+h*i),1-2*(i*i+j*j))
        val refined=refine(r,a,b,w)
        val tr=DoubleArray(3){row->bc[row]-(0..2).sumOf{refined[row*3+it]*ac[it]}}
        val transform=RigidTransform3D(refined,CalibrationPoint(tr[0],tr[1],tr[2]))
        return RigidCalibrationFit(transform,evaluate(transform,points))
    }

    /** Gauss–Newton polish of Horn's rotation on the centred controls. Horn's 4×4 eigenproblem squares the
     * conditioning: with a weakly observed axis (nearly collinear controls) its eigenvector carries ~eps/gap of
     * roundoff (1e-5 rad was observed for a 30 m line with a 0.1 mm offset). Solving for a small rotation vector ω
     * (b − R a ≈ ω × R a) with geokit-core's QR least squares works on the residuals directly. A step is kept only if it
     * does not increase the weighted objective, so a well-conditioned Horn solution is unchanged in substance.
     */
    private fun refine(r0:DoubleArray,a:List<DoubleArray>,b:List<DoubleArray>,w:DoubleArray):DoubleArray {
        fun objective(r:DoubleArray)=a.indices.sumOf{i->(0..2).sumOf{k->val e=b[i][k]-(0..2).sumOf{r[k*3+it]*a[i][it]};w[i]*e*e}}
        var r=r0;var best=objective(r)
        repeat(3){
            if(best==0.0)return r
            val rows=ArrayList<DoubleArray>(3*a.size);val obs=ArrayList<Double>(3*a.size);val wts=ArrayList<Double>(3*a.size)
            for(i in a.indices){
                val q=DoubleArray(3){k->(0..2).sumOf{r[k*3+it]*a[i][it]}}
                rows.add(doubleArrayOf(0.0,q[2],-q[1]));rows.add(doubleArrayOf(-q[2],0.0,q[0]));rows.add(doubleArrayOf(q[1],-q[0],0.0))
                for(k in 0..2){obs.add(b[i][k]-q[k]);wts.add(w[i])}
            }
            val omega=try{WeightedLeastSquares.solve(rows.toTypedArray(),obs.toDoubleArray(),wts.toDoubleArray()).parameters()}
                catch(_:IllegalArgumentException){return r}
            val next=multiply(rodrigues(omega),r)
            val value=objective(next)
            if(!(value<=best))return r
            r=next;best=value
        }
        return r
    }

    private fun rodrigues(v:DoubleArray):DoubleArray {
        val angle=sqrt(v.sumOf{it*it})
        if(angle==0.0)return doubleArrayOf(1.0,0.0,0.0,0.0,1.0,0.0,0.0,0.0,1.0)
        val x=v[0]/angle;val y=v[1]/angle;val z=v[2]/angle;val c=cos(angle);val s=sin(angle);val t=1-c
        return doubleArrayOf(c+x*x*t,x*y*t-z*s,x*z*t+y*s, y*x*t+z*s,c+y*y*t,y*z*t-x*s, z*x*t-y*s,z*y*t+x*s,c+z*z*t)
    }

    private fun multiply(p:DoubleArray,q:DoubleArray)=DoubleArray(9){k->(0..2).sumOf{p[(k/3)*3+it]*q[it*3+k%3]}}
    public fun evaluate(transform:RigidTransform3D,points:List<ControlPoint>):ResidualReport {
        val w=weights(points)
        val residuals=points.map{p->val q=transform.apply(p.source);ControlResidual(p.id,CalibrationPoint(p.target.eastM-q.eastM,p.target.northM-q.northM,p.target.upM-q.upM))}
        return report(residuals,w)
    }
    private fun weights(points:List<ControlPoint>):DoubleArray {
        require(points.isNotEmpty()&&points.map{it.id}.toSet().size==points.size)
        val m=points.maxOf{it.weight}
        return DoubleArray(points.size){points[it].weight/m}.also{require(it.all{v->v>0})}
    }
    private fun largestEigenvector(a:DoubleArray):DoubleArray {
        val v=DoubleArray(16){if(it%5==0)1.0 else 0.0}
        val scale=a.maxOf{abs(it)}
        require(scale.isFinite()){"Rigid fit overflow"}
        requireGeometry(scale>0){"Unobservable rigid rotation"}
        for(i in a.indices)a[i]/=scale
        repeat(128){
            var p=0;var q=1
            for(i in 0..3)for(j in i+1..3)if(abs(a[4*i+j])>abs(a[4*p+q])){p=i;q=j}
            val x=a[4*p+q]
            if(abs(x)<1e-15){
                val order=(0..3).sortedByDescending{a[5*it]}
                requireGeometry(a[5*order[0]]-a[5*order[1]]>1e-12){"Ambiguous rigid rotation"}
                return DoubleArray(4){v[4*it+order[0]]}
            }
            val theta=.5*atan2(2*x,a[5*q]-a[5*p]);val c=cos(theta);val s=sin(theta)
            val pp=a[5*p];val qq=a[5*q]
            for(k in 0..3)if(k!=p&&k!=q){
                val kp=a[4*k+p];val kq=a[4*k+q]
                a[4*k+p]=c*kp-s*kq;a[4*p+k]=a[4*k+p]
                a[4*k+q]=s*kp+c*kq;a[4*q+k]=a[4*k+q]
            }
            a[5*p]=c*c*pp-2*c*s*x+s*s*qq;a[5*q]=s*s*pp+2*c*s*x+c*c*qq
            a[4*p+q]=0.0;a[4*q+p]=0.0
            for(k in 0..3){val kp=v[4*k+p];val kq=v[4*k+q];v[4*k+p]=c*kp-s*kq;v[4*k+q]=s*kp+c*kq}
        }
        error("Rigid fit eigensolver did not converge")
    }
}
