package app.surrealar.ui.viewpoints

import app.surrealar.coords.CoordinateFormat
import app.surrealar.domain.model.Coordinate
import app.surrealar.domain.model.Model
import app.surrealar.settings.model.LinearUnit
import app.surrealar.ui.openinar.placement.resolveDisplayPlacement
import io.github.pennstatecs.geokit.ar.model.ModelPlacement
import java.util.Locale

/**
 * The resolved saved placement as a display [ModelPlacement], for the detail-screen summary — the shared
 * canonical resolution ([resolveDisplayPlacement]): the adjustment from the authoritative canonical
 * columns, the anchoring metadata from the retained columns + model defaults.
 */
internal object CoordinateModelPlacementDetails {
    fun resolve(c:Coordinate,m:Model):ModelPlacement = c.resolveDisplayPlacement(m)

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
