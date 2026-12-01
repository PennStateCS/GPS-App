package app.surrealar.ui.viewpoints

import app.surrealar.coords.CoordinateFormat
import app.surrealar.domain.model.Coordinate
import app.surrealar.domain.model.Model
import app.surrealar.settings.model.LinearUnit
import io.github.pennstatecs.geokit.ar.model.ModelPlacement
import io.github.pennstatecs.geokit.ar.model.PlacementResolution
import java.util.Locale

/** Same resolver as AR: point overrides, model defaults, then sanitized hard defaults. */
internal object CoordinateModelPlacementDetails {
    fun resolve(c:Coordinate,m:Model):ModelPlacement=PlacementResolution.resolve(
        scale=c.modelScale,defaultScale=m.defaultScale,
        yawDeg=c.modelYawDeg,defaultYawDeg=m.defaultYawDeg,
        pitchDeg=c.modelPitchDeg,rollDeg=c.modelRollDeg,
        verticalOffsetM=c.modelVerticalOffsetM,
        originOffsetXM=c.modelOriginOffsetXM,originOffsetYM=c.modelOriginOffsetYM,originOffsetZM=c.modelOriginOffsetZM,
        defaultOriginOffsetXM=m.originOffsetXM,defaultOriginOffsetYM=m.originOffsetYM,defaultOriginOffsetZM=m.originOffsetZM,
        placementOrigin=c.modelPlacementOrigin,moveEastM=c.modelMoveEastM,moveNorthM=c.modelMoveNorthM,moveUpM=c.modelMoveUpM)

    fun summary(c:Coordinate,m:Model,unit:LinearUnit):List<String> {
        val p=resolve(c,m)
        fun length(v:Float)=CoordinateFormat.delta(v.toDouble(),unit)
        fun angle(v:Float)=String.format(Locale.US,"%.3f°",v)
        return listOf(
            "Resolved saved placement",
            String.format(Locale.US,"Scale multiplier %.4f×",p.scale),
            "Yaw ${angle(p.yawDeg)} CCW · pitch ${angle(p.pitchDeg)} · roll ${angle(p.rollDeg)}",
            "Origin: "+p.placementOrigin.name.lowercase(Locale.US).replace('_',' '),
            "Local XYZ offset: ${length(p.originOffsetXM)}, ${length(p.originOffsetYM)}, ${length(p.originOffsetZM)}",
            "Vertical offset: ${length(p.verticalOffsetM)}",
            "Saved ENU move: E ${length(p.moveEastM)} · N ${length(p.moveNorthM)} · U ${length(p.moveUpM)}"
        )
    }
}
