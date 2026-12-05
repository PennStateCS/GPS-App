package io.github.pennstatecs.geokit.georef

import io.github.pennstatecs.geokit.datum.FrameKind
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
    /** Orthometric heights: geodetic placement needs a geoid model, which GeoKit does not apply. ERROR for a projected grid. */
    ORTHOMETRIC_HEIGHTS,
    /** A site vertical datum with no relation to geodetic heights. ERROR for a projected grid, INFO for a site grid. */
    LOCAL_VERTICAL_DATUM,
    /**
     * No coordinate epoch on one side. ERROR when compared against a working frame that is global (dynamic) or not
     * recognised; WARNING for a plate-fixed frame or when no working frame was given.
     */
    EPOCH_MISSING,
    /** Both epochs are given and differ, but the largest possible site motion over the difference is within tolerance. */
    EPOCH_DIFFERS,
    /** Both epochs are given and the largest possible site motion over the difference exceeds tolerance. ERROR. */
    EPOCH_MISMATCH,
    /** The georeferencing frame differs from (or cannot be shown to equal) the working frame; nothing is transformed. ERROR. */
    FRAME_MISMATCH,
    /** The two frame labels are aliases with identical coordinate numbers (WGS84 (ITRF2014) and ITRF2014). INFO. */
    FRAME_ALIAS,
    /** The frame label is not a frame GeoKit knows; it is matched by label only and its kind (static or dynamic) is unknown. */
    FRAME_UNRECOGNISED,
    /** The frame is a datum ensemble (WGS 84 with no realisation), accurate to 2 m only. ERROR when the tolerance is finer. */
    FRAME_ENSEMBLE,
    /** No working frame was given, so frame and epoch compatibility were not checked. WARNING. */
    WORKING_FRAME_UNSPECIFIED,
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
    public class TangentPlane internal constructor(public val origin: GeodeticPosition, override val modelToEnu: Affine3) :
        PlacementPlan(), ExecutablePlacementPlan {
        override val reference: GeodeticPosition get() = origin
    }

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
        override val reference: GeodeticPosition,
        public val approximation: GridLocalApproximation,
        public val distortion: ExtentDistortionReport,
        public val toleranceM: Double,
        override val modelToEnu: Affine3,
        public val similarity: SimilarityTransform3?,
        public val similarityExtraErrorM: Double,
        /** Grid coordinates of the model-extent centre, the point [approximation] is taken about. */
        internal val gridCentre: TargetPosition,
    ) : PlacementPlan(), ExecutablePlacementPlan {
        /** True when [modelToEnu] is itself a similarity (to 10⁻⁹). */
        public val isSimilarity: Boolean get() = modelToEnu.toSimilarity() != null
    }

    /**
     * No single affine map is good enough: transform points individually (inverse projection, then geodetic → ENU), or
     * split the model into tiles each with its own [LocalApproximation].
     */
    public class PerPointProjection internal constructor(
        public val approximation: GridLocalApproximation,
        public val distortion: ExtentDistortionReport,
        public val toleranceM: Double,
    ) : PlacementPlan()

    /** The georeferencing gives no route to geodetic coordinates; place by registering to surveyed control. */
    public class ControlRegistrationRequired internal constructor(public val reason: String) : PlacementPlan()

    /** Placement cannot be planned from this georeferencing; [reason] says why. */
    public class Unavailable internal constructor(public val reason: String) : PlacementPlan()

    /**
     * Validation found at least one ERROR, so no placement may be executed. [blockingIssues] are the errors.
     * [diagnostic] is what would have been planned without them, kept for display and investigation only: it is not
     * validated and must not be used to place the model.
     */
    public class Blocked internal constructor(public val blockingIssues: List<GeoreferenceIssue>, public val diagnostic: PlacementPlan) : PlacementPlan() {
        public val reason: String get() = blockingIssues.joinToString("; ") { "${it.code}: ${it.message}" }
    }
}

/**
 * A plan that one affine transform executes: [modelToEnu] maps model points (model units and axes) to east/north/up
 * metres about [reference]. Only validation creates one, and [GeoreferenceValidationResult.executablePlan] hands it out
 * only when there are no errors.
 */
public sealed interface ExecutablePlacementPlan {
    public val reference: GeodeticPosition
    public val modelToEnu: Affine3
}

/**
 * Outcome of [GeoreferenceValidation.validate]. Fail-safe: when any issue is an ERROR, [plan] is
 * [PlacementPlan.Blocked], [executablePlan] is null and [placementPipeline] returns null. The unconditional
 * calculation stays available as [diagnosticPlan] for display.
 */
public class GeoreferenceValidationResult internal constructor(
    public val georeferencing: ModelGeoreferencing,
    public val issues: List<GeoreferenceIssue>,
    /** The plan computed regardless of errors. For diagnostics only: it may be in the wrong frame or vertical datum. */
    public val diagnosticPlan: PlacementPlan,
    /** Frame and epoch comparison with the working frame; null when no working frame was given or the model has no frame. */
    public val frameCompatibility: FrameCompatibility?,
) {
    public val errors: List<GeoreferenceIssue> get() = issues.filter { it.severity == ValidationSeverity.ERROR }
    public val warnings: List<GeoreferenceIssue> get() = issues.filter { it.severity == ValidationSeverity.WARNING }
    public val hasErrors: Boolean get() = issues.any { it.severity == ValidationSeverity.ERROR }
    public fun has(code: GeoreferenceIssueCode): Boolean = issues.any { it.code == code }
    public fun severityOf(code: GeoreferenceIssueCode): ValidationSeverity? = issues.firstOrNull { it.code == code }?.severity

    /** The plan to act on: [PlacementPlan.Blocked] when there is any ERROR, otherwise [diagnosticPlan]. */
    public val plan: PlacementPlan = errors.let { if (it.isEmpty()) diagnosticPlan else PlacementPlan.Blocked(it, diagnosticPlan) }

    /** The single-affine plan, or null when blocked or when the plan is not a single affine map. */
    public val executablePlan: ExecutablePlacementPlan? get() = plan as? ExecutablePlacementPlan

    /**
     * The staged placement of this validated plan into east/north/up metres about [ExecutablePlacementPlan.reference],
     * relative to [workingOrigin] (ENU coordinates; default the reference itself). Stages: optional [embedded], units,
     * axes, then one GEOREFERENCING stage holding the georeferencing AND the grid → ENU map, then the optional working-
     * frame stages. Its composite equals [ExecutablePlacementPlan.modelToEnu] (shifted by the working origin) to
     * rounding. Null when there is no executable plan.
     *
     * [embedded] is applied first, in raw model space, before the validated georeferencing. The single-affine
     * distortion bound in the plan was measured over the extent passed to [GeoreferenceValidation.validate]; if
     * [embedded] moves or enlarges the model past that extent, re-validate with the post-embedded extent, because the
     * bound no longer describes the placed geometry.
     */
    public fun placementPipeline(
        workingOrigin: TargetPosition = TargetPosition(0.0, 0.0, 0.0),
        embedded: Affine3? = null,
        adjustment: io.github.pennstatecs.geokit.geometry.PivotAdjustment? = null,
        registrationCorrection: io.github.pennstatecs.geokit.geometry.RigidTransform3? = null,
        targetPlacement: Affine3? = null,
    ): ModelPlacementPipeline? {
        val p = executablePlan ?: return null
        val shift = Affine3.translation(Vector3(-workingOrigin.x, -workingOrigin.y, -workingOrigin.z))
        val toEnu = when (p) {
            is PlacementPlan.TangentPlane -> georeferencing.horizontalPlacement(georeferencing.origin)
            is PlacementPlan.LocalApproximation -> p.approximation.localAffine() * georeferencing.horizontalPlacement(p.gridCentre)
        }
        return ModelPlacementPipeline.build(georeferencing, "georeferencing to ENU", shift * toEnu, workingOrigin,
            embedded, adjustment, registrationCorrection, targetPlacement)
    }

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
     *   check. This must be the extent the georeferencing actually consumes — after any embedded or model-file
     *   transform (see [GeoreferenceValidationResult.placementPipeline]'s `embedded`). The single-affine distortion
     *   bound holds only over this extent. Null: only the origin is checked and the plan uses a zero-size extent.
     * @param workingFrame frame and epoch of the caller's coordinates (for example the GNSS solution's). Compared with
     *   [FrameCompatibility.assess]: a different frame, an epoch difference whose possible motion exceeds [toleranceM],
     *   a missing epoch in a dynamic or unrecognised frame, and an ensemble frame finer than 2 m are ERRORs, because
     *   GeoKit applies no frame transformation or velocity model. Null: not checked (WORKING_FRAME_UNSPECIFIED).
     * @param toleranceM 3D tolerance for one affine placement over the extent.
     */
    public fun validate(
        georeferencing: ModelGeoreferencing,
        modelExtent: Box3? = null,
        workingFrame: FrameEpoch? = null,
        toleranceM: Double = 0.01,
        elevationScaling: ElevationScaling = ElevationScaling.GAUSSIAN_MEAN_RADIUS,
    ): GeoreferenceValidationResult {
        require(toleranceM.isFinite() && toleranceM > 0) { "Tolerance must be positive" }
        val issues = ArrayList<GeoreferenceIssue>()
        fun add(c: GeoreferenceIssueCode, s: ValidationSeverity, m: String) { issues += GeoreferenceIssue(c, s, m) }

        if (georeferencing.provenance.authority != GeoreferenceAuthority.AUTHORITATIVE)
            add(GeoreferenceIssueCode.NOT_AUTHORITATIVE, ValidationSeverity.WARNING,
                "Georeferencing is ${georeferencing.provenance.authority} (${georeferencing.provenance.source}); confirm it against control")
        // A projected grid is placed geodetically, which needs ellipsoidal heights; a site grid is placed by control.
        val verticalBlocks = georeferencing is ModelGeoreferencing.ProjectedGrid
        val vSeverity = if (verticalBlocks) ValidationSeverity.ERROR else ValidationSeverity.INFO
        when (val v = georeferencing.vertical) {
            is VerticalReference.Orthometric -> add(GeoreferenceIssueCode.ORTHOMETRIC_HEIGHTS, vSeverity,
                "Heights are ${v.datum}${v.geoidModel?.let { " (geoid $it)" } ?: " with no geoid model named"}; ellipsoidal heights need a geoid model, which is not applied")
            is VerticalReference.LocalDatum -> add(GeoreferenceIssueCode.LOCAL_VERTICAL_DATUM, vSeverity,
                "Heights are relative to a site datum (${v.description})${if (verticalBlocks) "; no relation to ellipsoidal heights is known" else ""}")
            is VerticalReference.Ellipsoidal -> {}
        }
        val frame = when (georeferencing) {
            is ModelGeoreferencing.ProjectedGrid -> georeferencing.frame
            is ModelGeoreferencing.LocalTangentPlane -> georeferencing.frame
            is ModelGeoreferencing.LocalEngineering -> null
        }
        val compatibility = if (frame != null && workingFrame != null) FrameCompatibility.assess(frame, workingFrame, toleranceM) else null
        if (frame != null && workingFrame == null) {
            add(GeoreferenceIssueCode.WORKING_FRAME_UNSPECIFIED, ValidationSeverity.WARNING,
                "No working frame given: frame and epoch compatibility with ${frame.frameId} were not checked")
            if (frame.epochYear == null) add(GeoreferenceIssueCode.EPOCH_MISSING, ValidationSeverity.WARNING,
                "No coordinate epoch for ${frame.frameId}; positions in a dynamic frame move by centimetres per year")
        }
        if (frame != null && workingFrame != null && compatibility != null) frameIssues(frame, workingFrame, compatibility, toleranceM, ::add)

        val samples = sampleModel(modelExtent)
        val plan: PlacementPlan = when (georeferencing) {
            is ModelGeoreferencing.LocalEngineering -> {
                add(GeoreferenceIssueCode.NO_GEODETIC_RELATION, ValidationSeverity.INFO, "Site grid '${georeferencing.siteDescription}' has no relation to a geodetic frame")
                PlacementPlan.ControlRegistrationRequired("Site grid with no geodetic relation: register the model to surveyed control points")
            }
            is ModelGeoreferencing.LocalTangentPlane -> PlacementPlan.TangentPlane(georeferencing.originGeodetic, georeferencing.localAffine(georeferencing.origin))
            is ModelGeoreferencing.ProjectedGrid -> planProjected(georeferencing, samples, toleranceM, elevationScaling, ::add)
        }
        return GeoreferenceValidationResult(georeferencing, issues.toList(), plan, compatibility)
    }

    private fun frameIssues(
        model: FrameEpoch, working: FrameEpoch, c: FrameCompatibility, toleranceM: Double,
        add: (GeoreferenceIssueCode, ValidationSeverity, String) -> Unit,
    ) {
        val m = model.frameId; val w = working.frameId
        when (c.frameRelation) {
            FrameRelation.SAME_FRAME -> {}
            FrameRelation.ALIAS -> add(GeoreferenceIssueCode.FRAME_ALIAS, ValidationSeverity.INFO,
                "$m and $w have identical coordinate numbers by definition")
            FrameRelation.UNRECOGNISED_SAME_LABEL -> add(GeoreferenceIssueCode.FRAME_UNRECOGNISED, ValidationSeverity.WARNING,
                "$m is not a frame GeoKit knows; matched by label only, and whether it is static or dynamic is unknown")
            FrameRelation.DIFFERENT_FRAME -> add(GeoreferenceIssueCode.FRAME_MISMATCH, ValidationSeverity.ERROR,
                "Georeferencing is in $m but the working frame is $w; no frame transformation is applied")
            FrameRelation.UNRECOGNISED_DIFFERENT_LABEL -> add(GeoreferenceIssueCode.FRAME_MISMATCH, ValidationSeverity.ERROR,
                "Georeferencing is in $m but the working frame is $w, and at least one is not a frame GeoKit knows; they cannot be shown to be the same")
        }
        if (c.ensemble) {
            val sev = if (toleranceM < FrameCompatibility.ENSEMBLE_ACCURACY_M) ValidationSeverity.ERROR else ValidationSeverity.WARNING
            add(GeoreferenceIssueCode.FRAME_ENSEMBLE, sev,
                "WGS 84 with no realisation is a datum ensemble accurate to ${FrameCompatibility.ENSEMBLE_ACCURACY_M} m; tolerance is $toleranceM m")
        }
        when (c.epochRelation) {
            EpochRelation.MATCH, EpochRelation.NOT_APPLICABLE -> {}
            EpochRelation.DIFFERS_WITHIN_TOLERANCE -> add(GeoreferenceIssueCode.EPOCH_DIFFERS, ValidationSeverity.WARNING,
                "Epochs ${model.epochYear} and ${working.epochYear} differ by ${c.epochDifferenceYears} yr; sites move at most ${c.motionBoundM} m, within $toleranceM m")
            EpochRelation.DIFFERS_BEYOND_TOLERANCE -> add(GeoreferenceIssueCode.EPOCH_MISMATCH, ValidationSeverity.ERROR,
                "Epochs ${model.epochYear} and ${working.epochYear} differ by ${c.epochDifferenceYears} yr; sites may move up to ${c.motionBoundM} m, more than $toleranceM m, and no velocity model is applied")
            EpochRelation.MISSING -> {
                val static = c.kind == FrameKind.PLATE_FIXED
                val which = listOfNotNull(if (model.epochYear == null) "model" else null, if (working.epochYear == null) "working" else null).joinToString(" and ")
                add(GeoreferenceIssueCode.EPOCH_MISSING, if (static) ValidationSeverity.WARNING else ValidationSeverity.ERROR,
                    "No $which coordinate epoch for $m; " + if (static) "a plate-fixed frame moves by millimetres per year away from plate boundaries"
                    else "in a ${if (c.kind == null) "frame of unknown kind" else "global (dynamic) frame"} the motion between epochs cannot be bounded")
            }
        }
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
        // The vertical-reference ERROR has already been reported in validate().
        if (ellipsoid == null) return PlacementPlan.Unavailable("Heights are not ellipsoidal: a geoid model is needed to place the model geodetically, and none is applied")

        val targets = samples.map { g.toTarget(it) }
        val centre = g.toTarget(Vector3((samples.minOf { it.x } + samples.maxOf { it.x }) / 2, (samples.minOf { it.y } + samples.maxOf { it.y }) / 2,
            (samples.minOf { it.z } + samples.maxOf { it.z }) / 2))
        val approx = GridLocalApproximation(p, centre.x, centre.y, centre.z, ellipsoid, elevationScaling)
        val report = ExtentDistortion.analyse(approx, targets.map { Vector3(it.x, it.y, it.z) })
        return if (report.sampledMaxErrorWithin(toleranceM)) {
            val affine = approx.localAffine() * g.localAffine(centre)
            val sim = nearestSimilarity(affine)
            val simErr = sim?.let { s -> samples.maxOf { (s.applyPoint(it) - affine.applyPoint(it)).norm } } ?: Double.NaN
            PlacementPlan.LocalApproximation(approx.reference, approx, report, toleranceM, affine, sim, simErr, centre)
        } else {
            add(GeoreferenceIssueCode.EXTENT_EXCEEDS_LOCAL_APPROXIMATION, ValidationSeverity.WARNING,
                "One affine placement is off by up to ${report.maxErrorM} m over the model (tolerance $toleranceM m)")
            PlacementPlan.PerPointProjection(approx, report, toleranceM)
        }
    }
}
