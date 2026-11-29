package app.surrealar.ui.openinar

import io.github.pennstatecs.geokit.ar.frame.ArFrames
import io.github.pennstatecs.geokit.ar.calibration.CalibrationPoint
import io.github.pennstatecs.geokit.ar.calibration.HeadingTransform
import io.github.pennstatecs.geokit.ar.model.ModelBounds
import io.github.pennstatecs.geokit.ar.model.ModelPlacement
import io.github.pennstatecs.geokit.ar.model.Vec3
import io.github.pennstatecs.geokit.ar.model.ModelMove

/** Compose an anchor-origin ENU correction with the renderer's existing placement.
 * Current renderer matrix is T(nudge) Ry(yaw) Rx(pitch) Rz(roll) base.
 * The correction rotates the OUTER nudge as well as the model basis. */
internal object RegistrationComposition {
    fun delta(placement: ModelPlacement, correction: HeadingTransform): ModelMove {
        // resolveOffsets uses bounds only for the inner anchor point; outer nudge
        // depends solely on the placement origin preset and configured offsets.
        val offsets = ModelBounds(Vec3(0f,0f,0f),Vec3(0f,0f,0f)).resolveOffsets(
            placement.placementOrigin,
            Vec3(placement.originOffsetXM,placement.originOffsetYM,placement.originOffsetZM),
            placement.verticalOffsetM)
        val n = io.github.pennstatecs.geokit.ar.model.ModelTransform.nudge(offsets,placement)
        val (east,north,up) = ArFrames.anchorToEnu(n.x.toDouble(),n.y.toDouble(),n.z.toDouble())
        val old = CalibrationPoint(east,north,up)
        val next = correction.apply(old)
        val move = ModelMove((next.eastM-old.eastM).toFloat(),
            (next.northM-old.northM).toFloat(),(next.upM-old.upM).toFloat(),
            (-correction.headingDeg).toFloat())
        require(listOf(move.eastM,move.northM,move.upM,move.yawDeg).all { it.isFinite() })
        val candidate = placement + move
        require(listOf(candidate.moveEastM,candidate.moveNorthM,candidate.moveUpM,candidate.yawDeg)
            .all { it.isFinite() })
        return move
    }
}
