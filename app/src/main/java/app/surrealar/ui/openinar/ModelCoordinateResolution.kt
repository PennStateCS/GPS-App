package app.surrealar.ui.openinar

import io.github.pennstatecs.geokit.ar.calibration.CalibrationPoint
import io.github.pennstatecs.geokit.ar.calibration.ControlPoint
import io.github.pennstatecs.geokit.local.LocalEnu
import io.github.pennstatecs.geokit.models.mesh.MeshPoint

/**
 * Immutable placement snapshot: flattened authored XYZ -> renderer anchor EUS metres ->
 * surveyed ENU metres. No AR tracking/world matrix is used.
 *
 * Both geographic origins must already be expressed in the same WGS84 realization/epoch,
 * with known ellipsoidal heights. The caller must reject terrain/ground-snapped anchors
 * and unresolved vertical references. Frame IDs identify that full survey provenance.
 */
internal class ModelCoordinateResolution(
    val modelRevision: String,
    val surveyFrame: String,
    correctionMatrix: FloatArray,
    private val anchor: LocalEnu,
    private val survey: LocalEnu
) {
    private val matrix = correctionMatrix.copyOf()
    init {
        require(modelRevision.isNotBlank() && surveyFrame.isNotBlank())
        require(matrix.size == 16 && matrix.all { it.isFinite() })
        require(matrix[3] == 0f && matrix[7] == 0f && matrix[11] == 0f && matrix[15] == 1f)
        val a = matrix.map { it.toDouble() }
        val det = a[0]*(a[5]*a[10]-a[9]*a[6]) -
            a[4]*(a[1]*a[10]-a[9]*a[2]) + a[8]*(a[1]*a[6]-a[5]*a[2])
        require(det.isFinite() && det > 0.0) { "Invalid placement basis" }
        require(anchor.ellipsoid == survey.ellipsoid) { "Ellipsoid mismatch" }
        for (origin in listOf(anchor, survey)) {
            require(origin.originLatDeg.isFinite() && origin.originLatDeg in -90.0..90.0)
            require(origin.originLonDeg.isFinite() && origin.originLonDeg in -180.0..180.0)
            require(origin.originHeightM.isFinite())
        }
    }

    fun resolve(local: MeshPoint): CalibrationPoint {
        require(listOf(local.x, local.y, local.z).all { it.isFinite() })
        fun axis(i: Int): Double = matrix[i]*local.x + matrix[i+4]*local.y +
            matrix[i+8]*local.z + matrix[i+12]
        val east = axis(0)
        val north = -axis(2)
        val up = axis(1)
        val relative = CalibrationPoint(east, north, up)
        if (anchor.originLatDeg == survey.originLatDeg &&
            anchor.originLonDeg == survey.originLonDeg &&
            anchor.originHeightM == survey.originHeightM) return relative
        // Rotate between tangent frames, not just add their origins. GeoKit handles
        // the ECEF/geodetic conversion in Double, including ellipsoidal curvature.
        val geo = anchor.toGeodetic(east, north, up)
        val enu = survey.toEnu(geo.latDeg, geo.lonDeg, geo.heightM)
        return CalibrationPoint(enu[0], enu[1], enu[2])
    }

    fun controls(manager: ControlPointCorrespondenceManager,
        role: ControlPointCorrespondenceManager.Role): List<ControlPoint> =
        manager.controls(role, modelRevision, surveyFrame, ::resolve)
}
