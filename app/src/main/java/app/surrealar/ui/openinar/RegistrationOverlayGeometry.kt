package app.surrealar.ui.openinar

import io.github.pennstatecs.geokit.ar.calibration.CalibrationPoint
import kotlin.math.hypot

/** Geometry in the common stored-anchor ENU frame; no screen pixels enter residual calculations. */
internal object RegistrationOverlayGeometry {
    const val DEFAULT_WARNING_M = 0.10

    data class Marker(val id: String, val role: ControlPointCorrespondenceManager.Role,
        val source: CalibrationPoint, val target: CalibrationPoint, val residualM: Double,
        val problematic: Boolean)

    fun markers(manager: ControlPointCorrespondenceManager, resolution: ModelCoordinateResolution,
        warningM: Double = DEFAULT_WARNING_M): List<Marker> {
        require(warningM.isFinite() && warningM > 0)
        return ControlPointCorrespondenceManager.Role.entries.flatMap { role ->
            resolution.controls(manager,role).map { p ->
                val d = hypot(hypot(p.target.eastM-p.source.eastM,p.target.northM-p.source.northM),
                    p.target.upM-p.source.upM)
                require(d.isFinite())
                Marker(p.id,role,p.source,p.target,d,d>warningM)
            }
        }
    }

    /** ENU -> anchor EUS -> AR world using the same raw anchor pose as Filament. */
    fun world(point: CalibrationPoint, anchor: FloatArray): FloatArray {
        require(anchor.size==16 && anchor.all { it.isFinite() })
        val x=point.eastM; val y=point.upM; val z=-point.northM
        return FloatArray(4) { i ->
            (anchor[i]*x+anchor[i+4]*y+anchor[i+8]*z+anchor[i+12]).toFloat()
        }.also { require(it.all { v -> v.isFinite() }) }
    }
}
