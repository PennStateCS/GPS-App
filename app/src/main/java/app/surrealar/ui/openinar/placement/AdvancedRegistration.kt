package app.surrealar.ui.openinar.placement

import io.github.pennstatecs.geokit.ar.calibration.ControlPoint
import io.github.pennstatecs.geokit.ar.calibration.InsufficientControlGeometryException
import io.github.pennstatecs.geokit.ar.calibration.ResidualReport
import io.github.pennstatecs.geokit.ar.calibration.RigidCalibration
import io.github.pennstatecs.geokit.ar.calibration.RigidTransform3D
import io.github.pennstatecs.geokit.ar.calibration.SimilarityCalibration
import io.github.pennstatecs.geokit.geometry.RigidTransform3
import io.github.pennstatecs.geokit.geometry.Rotation3
import io.github.pennstatecs.geokit.geometry.Vector3

/**
 * Phase 2 Milestones E/F — full-3D registration computed from the same control correspondences the
 * heading-only path uses, adopting geokit-ar's `RigidCalibration` (E, proper 3D rotation + translation
 * via weighted Horn + Gauss–Newton) and `SimilarityCalibration` (F, adds uniform scale).
 *
 * **Scope and safety.** This is the calculation + reporting layer. It does **not** change what the app
 * currently *applies*: the live registration apply path stays heading (yaw) + ENU translation through
 * `RegistrationComposition.delta` and the journaled move save, so field behaviour is unchanged. What
 * this adds:
 *  - a full-3D rigid solution, already bridged into the anchor **working (East-Up-South) frame** as a
 *    geokit-core [RigidTransform3] ready for [AuthoritativePlacement.withRegistrationCorrection] when
 *    the apply path is wired (next slice, with the Milestone B persistence);
 *  - a `tiltDeg` diagnostic — how far the 3D fit tilts the vertical away from a pure heading rotation,
 *    which for level, gravity-referenced survey work should be ~0; a large value flags a control or
 *    levelling problem rather than a correction to apply blindly;
 *  - **scale acknowledgement** (F): the similarity fit's uniform scale, reported in ppm with the
 *    caller's acceptance range and handedness resolution. Scale is reported, never silently applied —
 *    a scale far from 1 usually means a units or control error, not a real resize of the structure.
 *
 * The rigid solution is a strict generalisation of the heading-only fit: for horizontal control it
 * reproduces the same point mapping with `tiltDeg ≈ 0` (pinned by AdvancedRegistrationTest).
 */
object AdvancedRegistration {

    /**
     * ENU → anchor East-Up-South basis change, as a proper rotation: (east, north, up) ↦ (east, up,
     * −north) — the same flip as `ArFrames.enuToAnchor`, expressed as a [Rotation3] so it can conjugate
     * a transform. Determinant +1, so a rigid ENU transform stays a proper rigid transform in EUS.
     */
    private val ENU_TO_EUS: Rotation3 = Rotation3.fromMatrixRowMajor(
        doubleArrayOf(1.0, 0.0, 0.0, 0.0, 0.0, 1.0, 0.0, -1.0, 0.0),
    )

    /** The similarity fit's uniform scale, reported for acknowledgement; never applied here. */
    data class ScaleAcknowledgement(
        /** (scale − 1)·10⁶. Positive = the survey is larger than the model. */
        val scalePpm: Double,
        /** Whether the fitted scale fell inside the caller's acceptance range. Advisory only. */
        val withinRange: Boolean,
        /** False for planar/numerically unresolved handedness; an off-plane check is then informative. */
        val handednessResolved: Boolean,
    )

    class Solution internal constructor(
        /** The full-3D rigid fit in the ENU control frame. */
        val rigid: RigidTransform3D,
        /** The same rigid correction expressed in the anchor working (EUS) frame, for placement. */
        val rigidWorking: RigidTransform3,
        /** In-sample fit residuals (target − transformed source), metres. */
        val fitResiduals: ResidualReport,
        /** Total rotation angle of the rigid fit, degrees. */
        val rotationAngleDeg: Double,
        /** How far the fit tilts the vertical away from a pure heading rotation, degrees (~0 when level). */
        val tiltDeg: Double,
        /** Similarity scale acknowledgement (F); null when the similarity fit is unavailable. */
        val scale: ScaleAcknowledgement?,
    )

    /**
     * Compute the full-3D rigid fit (E) and, when determinable, the similarity scale (F) from the
     * weighted control correspondences [fit] (source = model, target = survey, ENU metres).
     *
     * @param minScale,[maxScale] the caller's advisory acceptance range for the similarity scale
     *   (default ±1 %); the estimate is reported, never clamped.
     * @throws InsufficientControlGeometryException when the controls cannot determine a 3D rotation
     *   (fewer than three, coincident, collinear, or ambiguous) — the caller falls back to the
     *   heading-only path exactly as today.
     */
    fun solve(fit: List<ControlPoint>, minScale: Double = 0.99, maxScale: Double = 1.01): Solution {
        val rigidFit = RigidCalibration.fit(fit)
        val rigid = rigidFit.transform
        val rot = Rotation3.fromMatrixRowMajor(rigid.rotation())
        val tiltDeg = Math.toDegrees(Rotation3.between(Vector3.Z, rot.apply(Vector3.Z)).angle)
        val scale = runCatching { SimilarityCalibration.fit(fit, minScale, maxScale) }.getOrNull()?.let {
            ScaleAcknowledgement((it.transform.scale - 1.0) * 1e6, !it.scaleOutsideRange, it.handednessResolved)
        }
        return Solution(
            rigid = rigid,
            rigidWorking = rigid.toWorkingFrame(),
            fitResiduals = rigidFit.fitResiduals,
            rotationAngleDeg = Math.toDegrees(rot.angle),
            tiltDeg = tiltDeg,
            scale = scale,
        )
    }

    /**
     * Bridge an ENU rigid correction into the anchor working (EUS) frame by conjugating the rotation
     * and rotating the translation: R' = F·R·Fᵀ, t' = F·t. Applying the result to an EUS-expressed
     * source yields the EUS-expressed target (AdvancedRegistrationTest pins this), so it is a drop-in
     * `registrationCorrection` for [AuthoritativePlacement].
     */
    fun RigidTransform3D.toWorkingFrame(): RigidTransform3 {
        val rEnu = Rotation3.fromMatrixRowMajor(rotation())
        val rEus = ENU_TO_EUS * rEnu * ENU_TO_EUS.inverse()
        val tEus = ENU_TO_EUS.apply(Vector3(translation.eastM, translation.northM, translation.upM))
        return RigidTransform3(rEus, tEus)
    }
}
