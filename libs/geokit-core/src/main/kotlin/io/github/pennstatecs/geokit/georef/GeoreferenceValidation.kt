package io.github.pennstatecs.geokit.georef

import io.github.pennstatecs.geokit.ellipsoid.GeodeticPosition
import io.github.pennstatecs.geokit.geometry.Affine3
import io.github.pennstatecs.geokit.geometry.Box3
import io.github.pennstatecs.geokit.geometry.Rotation3
import io.github.pennstatecs.geokit.geometry.SimilarityTransform3
import io.github.pennstatecs.geokit.geometry.Vector3
import io.github.pennstatecs.geokit.projection.ElevationScaling
import io.github.pennstatecs.geokit.projection.ExtentDistortion
import io.github.pennstatecs.geokit.projection.ExtentDistortionReport
import io.github.pennstatecs.geokit.projection.GridLocalApproximation
import io.github.pennstatecs.geokit.projection.ProjectionDistortion
import io.github.pennstatecs.geokit.projection.ProjectionMethod
import io.github.pennstatecs.geokit.projection.SpcsZones
import kotlin.math.abs

public enum class ValidationSeverity { INFO, WARNING, ERROR }

public enum class GeoreferenceIssueCode {
    /** Provenance is operator-entered or inferred. */
    NOT_AUTHORITATIVE,
    /** A projected georeferencing without a projection definition: no geographic position can be derived. */
    NO_PROJECTION,
    /** GeoKit has no inverse for the projection method. */
    NO_PROJECTION_INVERSE,
    /** Orthometric heights: geodetic placement needs a geoid model, which GeoKit does not apply. */
    ORTHOMETRIC_HEIGHTS,
    /** A site vertical datum with no relation to geodetic heights. */
    LOCAL_VERTICAL_DATUM,
    /** No coordinate epoch for the reference frame. */
    EPOCH_MISSING,
    /** The georeferencing frame differs from the frame the caller works in; no datum transformation is applied. */
    FRAME_MISMATCH,
    /** The CRS identifier is not a zone GeoKit knows, so the zone extent cannot be checked. */
    UNKNOWN_CRS,
    /** The model origin lies outside the named zone's area of use. */
    ORIGIN_OUTSIDE_ZONE,
    /** The projection is not numerically conformal at the origin (outside its valid area or at a discontinuity). */
    PROJECTION_INVALID_AT_ORIGIN,
    /** A model declared in grid lengths carries a horizontal scale other than 1. */
    GRID_MODEL_SCALED,
    /** A ground-length model's horizontal scale disagrees with the combined factor at the site. */
    GROUND_SCALE_INCONSISTENT,
    /** A site grid with no stated relation to any geodetic frame. */
    NO_GEODETIC_RELATION,
    /** One affine placement cannot reproduce the exact map over the model extent within tolerance. */
    EXTENT_EXCEEDS_LOCAL_APPROXIMATION,
}

public class GeoreferenceIssue(public val code: GeoreferenceIssueCode, public val severity: ValidationSeverity, public val message: String) {
    override fun toString(): String = "$severity $code: $message"
}

/**
 * How a model with a given georeferencing can be placed in a local east/north/up working frame (the frame an AR session
 * is aligned to), decided from the georeferencing and the model extent. Distinguishes a placement one affine transform
 * reproduces within tolerance from one that needs a nonlinear (per-point) map.
 */
public sealed class PlacementPlan {
    /** The target frame is already ENU about a known geodetic origin: placement is one exact rigid transform. */
    public class TangentPlane(public val origin: GeodeticPosition, public val modelToEnu: Affine3) : PlacementPlan()

    /**
     * One affine map model → ENU about [reference] reproduces every sampled model point within [toleranceM].
     * [modelToEnu] is that map. It is generally affine, not a similarity: a grid-length model is scaled by 1/c in plan
     * and not vertically. A ground-length model (horizontal scale ≈ c) comes out rigid.
     *
     * [similarity] is the nearest uniform-scale placement for consumers that accept only similarities (horizontal scale
     * kept, vertical scaled the same), and [similarityExtraErrorM] is its largest departure from [modelToEnu] over the
     * sampled model points; add it to [ExtentDistortionReport.maxErrorM] for the total.
     */
    public class LocalApproximation internal constructor(
        public val reference: GeodeticPosition,
        public val approximation: GridLocalApproximation,
        public val distortion: ExtentDistortionReport,
        public val toleranceM: Double,
        public val modelToEnu: Affine3,
        public val similarity: SimilarityTransform3?,
        public val similarityExtraErrorM: Double,
    ) : PlacementPlan() {
        /** True when [modelToEnu] is itself a similarity (to 10⁻⁹). */
        public val isSimilarity: Boolean get() = modelToEnu.toSimilarity() != null
    }

    /**
     * No single affine map is good enough: transform points individually (inverse projection, then geodetic → ENU), or
     * split the model into tiles each with its own [LocalApproximation].
     */
    public class PerPointProjection(
        public val approximation: GridLocalApproximation,
        public val distortion: ExtentDistortionReport,
        public val toleranceM: Double,
    ) : PlacementPlan()

    /** The georeferencing gives no route to geodetic coordinates; place by registering to surveyed control. */
    public class ControlRegistrationRequired(public val reason: String) : PlacementPlan()

    /** Placement cannot be planned from this georeferencing; [reason] says why. */
    public class Unavailable(public val reason: String) : PlacementPlan()
}

public class GeoreferenceValidationResult internal constructor(public val issues: List<GeoreferenceIssue>, public val plan: PlacementPlan) {
    public val hasErrors: Boolean get() = issues.any { it.severity == ValidationSeverity.ERROR }
    public fun has(code: GeoreferenceIssueCode): Boolean = issues.any { it.code == code }
    override fun toString(): String = "GeoreferenceValidationResult(plan=${plan::class.simpleName}, issues=$issues)"
}

/**
 * Checks a [ModelGeoreferencing] for what it can and cannot support and plans placement, returning findings instead of
 * throwing. Nothing is invented: a frame mismatch is reported, not transformed; orthometric heights are reported, not
 * converted.
 */
public object GeoreferenceValidation {
    /** Ground-scale tolerance against the combined factor at the site: 10 ppm (1 cm per km). */
    public const val GROUND_SCALE_TOLERANCE: Double = 1e-5

    /**
     * @param modelExtent model-space box (model units and axes); sampled on a 5 × 5 × 2 lattice for the distortion
     *   check. Null: only the origin is checked and the plan uses a zero-size extent.
     * @param workingFrameId frame of the caller's coordinates (for example the GNSS solution's frame); a mismatch with
     *   the georeferencing frame is an ERROR, because GeoKit applies no datum transformation.
     * @param toleranceM 3D tolerance for one affine placement over the extent.
     */
    public fun validate(
        georeferencing: ModelGeoreferencing,
        modelExtent: Box3? = null,
        workingFrameId: String? = null,
        toleranceM: Double = 0.01,
        elevationScaling: ElevationScaling = ElevationScaling.GAUSSIAN_MEAN_RADIUS,
    ): GeoreferenceValidationResult {
        require(toleranceM.isFinite() && toleranceM > 0) { "Tolerance must be positive" }
        val issues = ArrayList<GeoreferenceIssue>()
        fun add(c: GeoreferenceIssueCode, s: ValidationSeverity, m: String) { issues += GeoreferenceIssue(c, s, m) }

        if (georeferencing.provenance.authority != GeoreferenceAuthority.AUTHORITATIVE)
            add(GeoreferenceIssueCode.NOT_AUTHORITATIVE, ValidationSeverity.WARNING,
                "Georeferencing is ${georeferencing.provenance.authority} (${georeferencing.provenance.source}); confirm it against control")
        when (val v = georeferencing.vertical) {
            is VerticalReference.Orthometric -> add(GeoreferenceIssueCode.ORTHOMETRIC_HEIGHTS, ValidationSeverity.WARNING,
                "Heights are ${v.datum}${v.geoidModel?.let { " (geoid $it)" } ?: " with no geoid model named"}; ellipsoidal heights need a geoid model, which is not applied")
            is VerticalReference.LocalDatum -> add(GeoreferenceIssueCode.LOCAL_VERTICAL_DATUM, ValidationSeverity.INFO,
                "Heights are relative to a site datum (${v.description})")
            is VerticalReference.Ellipsoidal -> {}
        }
        val frame = when (georeferencing) {
            is ModelGeoreferencing.ProjectedGrid -> georeferencing.frame
            is ModelGeoreferencing.LocalTangentPlane -> georeferencing.frame
            is ModelGeoreferencing.LocalEngineering -> null
        }
        if (frame != null) {
            if (frame.epochYear == null) add(GeoreferenceIssueCode.EPOCH_MISSING, ValidationSeverity.WARNING,
                "No coordinate epoch for ${frame.frameId}; positions in a dynamic frame move by centimetres per year")
            if (workingFrameId != null && workingFrameId.trim() != frame.frameId.trim()) add(GeoreferenceIssueCode.FRAME_MISMATCH, ValidationSeverity.ERROR,
                "Georeferencing is in ${frame.frameId} but the working frame is $workingFrameId; no datum transformation is applied")
        }

        val samples = sampleModel(modelExtent)
        val plan: PlacementPlan = when (georeferencing) {
            is ModelGeoreferencing.LocalEngineering -> {
                add(GeoreferenceIssueCode.NO_GEODETIC_RELATION, ValidationSeverity.INFO, "Site grid '${georeferencing.siteDescription}' has no relation to a geodetic frame")
                PlacementPlan.ControlRegistrationRequired("Site grid with no geodetic relation: register the model to surveyed control points")
            }
            is ModelGeoreferencing.LocalTangentPlane -> PlacementPlan.TangentPlane(georeferencing.originGeodetic, georeferencing.localAffine(georeferencing.origin))
            is ModelGeoreferencing.ProjectedGrid -> planProjected(georeferencing, samples, toleranceM, elevationScaling, ::add)
        }
        return GeoreferenceValidationResult(issues.toList(), plan)
    }

    /**
     * For L = diag(a, b, c)·Q·u (Q orthogonal, u a unit factor; true of every placement built here): rows normalised give
     * Q, and the uniform scale keeps the horizontal rows' mean length. Null when the normalised rows are not a rotation.
     */
    internal fun nearestSimilarity(a: Affine3): SimilarityTransform3? {
        a.toSimilarity()?.let { return it }
        val l = a.linearRowMajor()
        val n = DoubleArray(3) { r -> kotlin.math.sqrt(l[3 * r] * l[3 * r] + l[3 * r + 1] * l[3 * r + 1] + l[3 * r + 2] * l[3 * r + 2]) }
        if (n.any { it == 0.0 }) return null
        val q = DoubleArray(9) { l[it] / n[it / 3] }
        val rot = runCatching { Rotation3.fromMatrixRowMajor(q, 1e-9) }.getOrNull() ?: return null
        return SimilarityTransform3((n[0] + n[1]) / 2, rot, a.translation)
    }

    private fun sampleModel(box: Box3?): List<Vector3> {
        if (box == null) return listOf(Vector3.ZERO)
        val out = ArrayList<Vector3>()
        for (i in 0..4) for (j in 0..4) for (k in 0..1) out += Vector3(
            box.min.x + (box.max.x - box.min.x) * i / 4, box.min.y + (box.max.y - box.min.y) * j / 4, if (k == 0) box.min.z else box.max.z)
        // Keep the third axis sampled too: which model axis is "up" depends on the axis convention.
        for (i in 0..4) for (k in 0..4) out += Vector3(box.min.x + (box.max.x - box.min.x) * i / 4, box.min.y, box.min.z + (box.max.z - box.min.z) * k / 4)
        out += box.centre
        return out
    }

    private fun planProjected(
        g: ModelGeoreferencing.ProjectedGrid, samples: List<Vector3>, toleranceM: Double, elevationScaling: ElevationScaling,
        add: (GeoreferenceIssueCode, ValidationSeverity, String) -> Unit,
    ): PlacementPlan {
        val p = g.projection ?: run {
            add(GeoreferenceIssueCode.NO_PROJECTION, ValidationSeverity.ERROR, "No projection definition for ${g.crsId}")
            return PlacementPlan.Unavailable("No projection definition for ${g.crsId}")
        }
        val o = g.origin
        val ll = ProjectionMethod.inverse(p, o.x, o.y) ?: run {
            add(GeoreferenceIssueCode.NO_PROJECTION_INVERSE, ValidationSeverity.ERROR, "GeoKit has no inverse for ${p.method}")
            return PlacementPlan.Unavailable("No inverse for ${p.method}")
        }
        val epsg = g.crsId.trim().uppercase().removePrefix("EPSG:").toIntOrNull()
        val zone = epsg?.let { SpcsZones.byEpsg(it) }
        if (zone == null) add(GeoreferenceIssueCode.UNKNOWN_CRS, ValidationSeverity.INFO, "${g.crsId} is not a zone GeoKit lists; zone extent not checked")
        else if (!zone.contains(ll.first, ll.second)) add(GeoreferenceIssueCode.ORIGIN_OUTSIDE_ZONE, ValidationSeverity.WARNING,
            "Origin (${ll.first}, ${ll.second}) is outside the area of use of ${zone.label}")
        val ellipsoid = (g.vertical as? VerticalReference.Ellipsoidal)?.ellipsoid
        val dist = runCatching { ProjectionDistortion.at(p, ll.first, ll.second, ellipsoid ?: io.github.pennstatecs.geokit.ellipsoid.Ellipsoid.GRS80) }.getOrNull()
        if (dist == null || !dist.isConformal()) {
            add(GeoreferenceIssueCode.PROJECTION_INVALID_AT_ORIGIN, ValidationSeverity.ERROR, "Projection is not well behaved at the origin")
            return PlacementPlan.Unavailable("Projection is not well behaved at the origin")
        }
        when (g.interpretation) {
            LengthInterpretation.GRID -> if (g.horizontalScale != 1.0) add(GeoreferenceIssueCode.GRID_MODEL_SCALED, ValidationSeverity.WARNING,
                "Model is declared in grid lengths but has horizontal scale ${g.horizontalScale}")
            LengthInterpretation.GROUND -> if (ellipsoid != null) {
                val cf = io.github.pennstatecs.geokit.projection.GridGroundScale(dist.pointScale, o.z, ll.first, ellipsoid).combinedFactor
                if (abs(g.horizontalScale - cf) > GROUND_SCALE_TOLERANCE) add(GeoreferenceIssueCode.GROUND_SCALE_INCONSISTENT, ValidationSeverity.WARNING,
                    "Ground model scale ${g.horizontalScale} differs from the combined factor $cf at the origin by ${(g.horizontalScale - cf) * 1e6} ppm")
            }
        }
        if (ellipsoid == null) return PlacementPlan.Unavailable("Heights are not ellipsoidal: a geoid model is needed to place the model geodetically, and none is applied")

        val targets = samples.map { g.toTarget(it) }
        val centre = g.toTarget(Vector3((samples.minOf { it.x } + samples.maxOf { it.x }) / 2, (samples.minOf { it.y } + samples.maxOf { it.y }) / 2,
            (samples.minOf { it.z } + samples.maxOf { it.z }) / 2))
        val approx = GridLocalApproximation(p, centre.x, centre.y, centre.z, ellipsoid, elevationScaling)
        val report = ExtentDistortion.analyse(approx, targets.map { Vector3(it.x, it.y, it.z) })
        return if (report.localApproximationSufficient(toleranceM)) {
            val affine = approx.localAffine() * g.localAffine(centre)
            val sim = nearestSimilarity(affine)
            val simErr = sim?.let { s -> samples.maxOf { (s.applyPoint(it) - affine.applyPoint(it)).norm } } ?: Double.NaN
            PlacementPlan.LocalApproximation(approx.reference, approx, report, toleranceM, affine, sim, simErr)
        } else {
            add(GeoreferenceIssueCode.EXTENT_EXCEEDS_LOCAL_APPROXIMATION, ValidationSeverity.WARNING,
                "One affine placement is off by up to ${report.maxErrorM} m over the model (tolerance $toleranceM m)")
            PlacementPlan.PerPointProjection(approx, report, toleranceM)
        }
    }
}
