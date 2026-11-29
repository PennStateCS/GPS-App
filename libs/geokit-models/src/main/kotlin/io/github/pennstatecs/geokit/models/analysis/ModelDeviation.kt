package io.github.pennstatecs.geokit.models.analysis

import io.github.pennstatecs.geokit.models.mesh.*
import io.github.pennstatecs.geokit.models.spatial.*
import io.github.pennstatecs.geokit.models.terrain.TerrainSurface
import kotlin.math.*

/** Identified check point, expressed in the same explicit ENU metre frame as the mesh. */
public class SurveyCheckPoint(public val id:String,public val point:MeshPoint) {
    init { require(id.isNotBlank()) }
}

/** Observed minus model residual. No sign is inferred for nearest-surface distance;
 * its up component is not the vertical-at-same-horizontal-location deviation.
 */
public class ModelResidual internal constructor(public val id:String,public val observed:MeshPoint,
    public val model:MeshPoint?,public val triangleIndex:Int?) {
    public val difference:MeshPoint? get()=model?.let{observed-it}
    public val horizontalM:Double? get()=difference?.let{hypot(it.x,it.y)}
    public val verticalM:Double? get()=difference?.z
    public val distanceM:Double? get()=difference?.norm()
}

/** Summary of matched points only; missing matches are counted, never replaced by zero.
 * Vertical bias is signed observed-minus-model. RMS values are population residual RMS.
 * Descriptive statistics do not establish survey accuracy or account for correlations.
 */
public class ModelDeviationReport internal constructor(residuals:List<ModelResidual>,
    public val matchedCount:Int,public val unmatchedCount:Int,
    public val meanVerticalM:Double?,public val verticalRmsM:Double?,
    public val horizontalRmsM:Double?,public val distanceRmsM:Double?,
    public val maxDistanceM:Double?) {
    public val residuals:List<ModelResidual> = java.util.Collections.unmodifiableList(ArrayList(residuals))
}

/** Batch comparisons against a static model. No CRS, calibration, or unit conversion inferred. */
public object ModelDeviation {
    /** Closest 3-D surface point within inclusive search radius. */
    public fun nearest(index:MeshSpatialIndex,checks:List<SurveyCheckPoint>,maxDistanceM:Double):ModelDeviationReport {
        require(!maxDistanceM.isNaN()&&maxDistanceM>=0)
        return report(checks){c->
            val m=index.nearestPoint(c.point,maxDistanceM)
            ModelResidual(c.id,c.point,m?.point,m?.triangleIndex)
        }
    }
    /** Compare at the same horizontal position against explicitly selected highest or
     * lowest surface. A miss is unmatched. No extrapolation across terrain holes.
     */
    public fun vertical(surface:TerrainSurface,checks:List<SurveyCheckPoint>,highest:Boolean):ModelDeviationReport =
        report(checks){c->
            val m=surface.elevation(c.point.x,c.point.y,highest)
            ModelResidual(c.id,c.point,m?.point,m?.triangleIndex)
        }

    private fun report(checks:List<SurveyCheckPoint>,match:(SurveyCheckPoint)->ModelResidual):ModelDeviationReport {
        require(checks.map{it.id}.toSet().size==checks.size){"Duplicate check point id"}
        val residuals=checks.map(match)
        var count=0;var mean=0.0;var maximum=0.0
        // Scaled sum of squares avoids overflow from squaring large residuals.
        class Rms {
            var scale=0.0;var ss=0.0
            fun add(x:Double){
                val a=abs(x);require(a.isFinite())
                if(a==0.0)return
                if(a>scale){val r=scale/a;ss=1+ss*r*r;scale=a}
                else{val r=a/scale;ss+=r*r}
            }
            fun value(n:Int)=scale*sqrt(ss/n)
        }
        val v=Rms();val h=Rms();val d=Rms()
        for(r in residuals){
            val delta=r.difference?:continue
            val horizontal=hypot(delta.x,delta.y);val distance=delta.norm()
            count++
            mean=mean*((count-1).toDouble()/count)+delta.z/count
            require(mean.isFinite())
            v.add(delta.z);h.add(horizontal);d.add(distance);maximum=max(maximum,distance)
        }
        return ModelDeviationReport(residuals,count,residuals.size-count,
            mean.takeIf{count>0},if(count==0)null else v.value(count),
            if(count==0)null else h.value(count),if(count==0)null else d.value(count),
            maximum.takeIf{count>0})
    }
}
