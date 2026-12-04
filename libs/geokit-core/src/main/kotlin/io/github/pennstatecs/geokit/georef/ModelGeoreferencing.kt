package io.github.pennstatecs.geokit.georef

import io.github.pennstatecs.geokit.ellipsoid.Ellipsoid
import io.github.pennstatecs.geokit.ellipsoid.GeodeticPosition
import io.github.pennstatecs.geokit.geometry.Affine3
import io.github.pennstatecs.geokit.geometry.Rotation3
import io.github.pennstatecs.geokit.geometry.SimilarityTransform3
import io.github.pennstatecs.geokit.geometry.Vector3
import io.github.pennstatecs.geokit.local.LocalEnu
import io.github.pennstatecs.geokit.projection.GridGroundScale
import io.github.pennstatecs.geokit.projection.ProjectionMethod
import io.github.pennstatecs.geokit.projection.SpcsProjection
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * A model or exchange-file length unit with its exact size in metres. Separate from
 * [io.github.pennstatecs.geokit.convert.LengthUnit], which lists only the output units of coordinate conversion.
 */
public enum class ModelLengthUnit(public val metres: Double) {
    METRE(1.0),
    MILLIMETRE(0.001),
    CENTIMETRE(0.01),
    /** International foot, exactly 0.3048 m. */
    FOOT(0.3048),
    /** US survey foot, exactly 1200/3937 m (still used by some State Plane definitions and legacy data). */
    US_SURVEY_FOOT(1200.0 / 3937.0),
}

/** A model axis with a sign, for example −X. */
public enum class SignedAxis(internal val index: Int, internal val sign: Double) {
    POS_X(0, 1.0), NEG_X(0, -1.0), POS_Y(1, 1.0), NEG_Y(1, -1.0), POS_Z(2, 1.0), NEG_Z(2, -1.0)
}

/**
 * Which model axes point to the target frame's local east (x′), north (y′) and up (z′) BEFORE the georeferencing
 * rotation. Must be a right-handed permutation: a mirrored mapping is rejected, because a handedness change is a
 * reflection that no georeferencing rotation can express. Nothing is inferred from the file format.
 */
public class ModelAxes(public val east: SignedAxis, public val north: SignedAxis, public val up: SignedAxis) {
    init {
        require(setOf(east.index, north.index, up.index).size == 3) { "Axes must be distinct" }
        val e = unit(east); val n = unit(north); val u = unit(up)
        require(((e cross n) dot u) > 0.0) { "Axis mapping is left-handed (a reflection)" }
    }

    /** Model-axis vector (metres) to (x′ east, y′ north, z′ up). */
    internal fun toLocal(v: Vector3): Vector3 = Vector3(pick(v, east), pick(v, north), pick(v, up))
    internal fun fromLocal(l: Vector3): Vector3 {
        val c = DoubleArray(3)
        c[east.index] = l.x * east.sign; c[north.index] = l.y * north.sign; c[up.index] = l.z * up.sign
        return Vector3(c[0], c[1], c[2])
    }

    private fun pick(v: Vector3, a: SignedAxis) = a.sign * when (a.index) { 0 -> v.x; 1 -> v.y; else -> v.z }
    private fun unit(a: SignedAxis) = Vector3(if (a.index == 0) a.sign else 0.0, if (a.index == 1) a.sign else 0.0, if (a.index == 2) a.sign else 0.0)
    override fun toString(): String = "ModelAxes(east=$east, north=$north, up=$up)"

    public companion object {
        /** CAD, IFC and survey convention: X east, Y north, Z up. */
        public val X_EAST_Y_NORTH_Z_UP: ModelAxes = ModelAxes(SignedAxis.POS_X, SignedAxis.POS_Y, SignedAxis.POS_Z)
        /** The SurReal AR glTF convention (`ArFrames`): +Y up, +Z north, so −X east. */
        public val GLTF_Z_NORTH: ModelAxes = ModelAxes(SignedAxis.NEG_X, SignedAxis.POS_Z, SignedAxis.POS_Y)
    }
}

/** The model's own Cartesian frame: its length unit and how its axes relate to east, north and up. */
public class ModelFrame(public val unit: ModelLengthUnit, public val axes: ModelAxes) {
    override fun toString(): String = "ModelFrame($unit, $axes)"
}

/** How heights are referenced. Conversions refuse what they cannot do rather than assume a datum. */
public sealed class VerticalReference {
    /** Heights above the named ellipsoid. */
    public class Ellipsoidal(public val ellipsoid: Ellipsoid) : VerticalReference()
    /** Heights in a named vertical datum (for example NAVD 88). Converting to ellipsoidal needs a geoid model. */
    public class Orthometric(public val datum: String, public val geoidModel: String?) : VerticalReference() {
        init { require(datum.isNotBlank()) { "Vertical datum name is required" } }
    }
    /** A site datum (for example "finished floor = 100.000"), with no defined relation to a geodetic height. */
    public class LocalDatum(public val description: String) : VerticalReference() {
        init { require(description.isNotBlank()) { "Describe the local vertical datum" } }
    }
}

/** Who established the georeferencing. */
public enum class GeoreferenceAuthority {
    /** Stated by the model's author or a surveyor (for example an IFC map conversion or a survey control report). */
    AUTHORITATIVE,
    /** Entered by an operator in the field or office. */
    OPERATOR_ENTERED,
    /** Derived by software (for example from embedded coordinates or a fit to control); needs confirmation. */
    INFERRED,
}

/** Provenance of a georeferencing: authority plus a free-text source (file name, report, person, date). */
public class GeoreferenceProvenance(public val authority: GeoreferenceAuthority, public val source: String) {
    init { require(source.isNotBlank()) { "State where the georeferencing came from" } }
}

/** Reference frame and epoch of target coordinates, preserved verbatim; GeoKit does not transform between frames here. */
public class FrameEpoch(public val frameId: String, public val epochYear: Double?) {
    init {
        require(frameId.isNotBlank()) { "Reference frame is required" }
        require(epochYear == null || (epochYear.isFinite() && epochYear in 1900.0..2200.0)) { "Epoch out of range" }
    }
}

/** A position in the target frame: easting/northing/height for grid and engineering targets, east/north/up for ENU. */
public class TargetPosition(public val x: Double, public val y: Double, public val z: Double) {
    init { require(x.isFinite() && y.isFinite() && z.isFinite()) { "Target coordinates must be finite" } }
    override fun toString(): String = "TargetPosition($x, $y, $z)"
}

/**
 * Authoritative georeferencing of a model expressed in local Cartesian coordinates.
 *
 * Every variant maps a model point p (model units, model axes) in four explicit steps:
 *
 * 1. units: p · unit.metres;
 * 2. axes: reorder into (x′ east, y′ north, z′ up) by [ModelFrame.axes];
 * 3. rotation θ about the up axis, counter-clockwise from the target's east (grid east for a projected target) to the
 *    model's x′ axis, and horizontal scale s (vertical is never scaled);
 * 4. translation to the target origin.
 *
 * Variants differ in what the target frame IS, which determines what further conversions are possible:
 *
 * - [ProjectedGrid]: a projected CRS (State Plane, UTM). Geographic coordinates are available when GeoKit has the
 *   projection's inverse and heights are ellipsoidal.
 * - [LocalTangentPlane]: east/north/up about a geodetic origin. Geographic coordinates are available.
 * - [LocalEngineering]: a site grid with no stated relation to any CRS. Geographic conversion is refused.
 *
 * No datum or frame transformation is applied or invented: target coordinates are in [FrameEpoch] as stated.
 */
public sealed class ModelGeoreferencing(
    public val model: ModelFrame,
    rotationRad: Double,
    public val horizontalScale: Double,
    public val vertical: VerticalReference,
    public val provenance: GeoreferenceProvenance,
) {
    /** θ, counter-clockwise from target east to the model's x′ (east-mapped) axis, in (−π, π]. */
    public val rotationRad: Double

    init {
        require(rotationRad.isFinite()) { "Rotation must be finite" }
        require(horizontalScale.isFinite() && horizontalScale > 0.0) { "Scale must be finite and positive" }
        require(abs(horizontalScale - 1.0) < 0.01) { "Scale $horizontalScale differs from 1 by 1 % or more: not a grid/ground factor" }
        var r = rotationRad % (2 * Math.PI)
        if (r > Math.PI) r -= 2 * Math.PI else if (r <= -Math.PI) r += 2 * Math.PI
        this.rotationRad = r
    }

    /** Target origin (the target coordinates of the model origin). */
    public abstract val origin: TargetPosition

    /** Model point (model units and axes) → target coordinates. */
    public fun toTarget(modelPoint: Vector3): TargetPosition {
        val l = model.axes.toLocal(modelPoint * model.unit.metres)
        val c = cos(rotationRad); val s = sin(rotationRad)
        return TargetPosition(
            origin.x + horizontalScale * (c * l.x - s * l.y),
            origin.y + horizontalScale * (s * l.x + c * l.y),
            origin.z + l.z,
        )
    }

    /** Target coordinates → model point (model units and axes); the exact inverse of [toTarget]. */
    public fun toModel(target: TargetPosition): Vector3 {
        // Differences first: target values may be 10⁶ m, the differences are model-sized.
        val dx = (target.x - origin.x) / horizontalScale; val dy = (target.y - origin.y) / horizontalScale
        val c = cos(rotationRad); val s = sin(rotationRad)
        val l = Vector3(c * dx + s * dy, -s * dx + c * dy, target.z - origin.z)
        return model.axes.fromLocal(l) * (1.0 / model.unit.metres)
    }

    /**
     * The map as a similarity transform from model metres in (x′, y′, z′) axes to target coordinates RELATIVE TO THE
     * ORIGIN. Exact only when [horizontalScale] is 1 (a similarity scales all axes); otherwise null, because the vertical
     * axis is deliberately not scaled.
     */
    public fun localSimilarity(): SimilarityTransform3? =
        if (horizontalScale != 1.0) null else SimilarityTransform3(1.0, Rotation3.fromAxisAngle(Vector3.Z, rotationRad), Vector3.ZERO)

    /** Steps 1–2 alone, as a linear map: model units and axes → metres in (x′ east, y′ north, z′ up). */
    public fun unitsAndAxes(): Affine3 {
        val m = DoubleArray(9)
        for ((row, a) in listOf(model.axes.east, model.axes.north, model.axes.up).withIndex()) m[3 * row + a.index] = a.sign * model.unit.metres
        return Affine3(m, Vector3.ZERO)
    }

    /**
     * Step 3 and the origin offset as an affine map from (x′, y′, z′) metres to target coordinates RELATIVE TO
     * [workingOrigin]: H·Rz(θ)·l + (origin − workingOrigin), with H = diag(s, s, 1). Not a similarity unless s = 1.
     */
    public fun horizontalPlacement(workingOrigin: TargetPosition): Affine3 {
        val c = cos(rotationRad); val s = sin(rotationRad); val h = horizontalScale
        return Affine3(doubleArrayOf(h * c, -h * s, 0.0, h * s, h * c, 0.0, 0.0, 0.0, 1.0),
            Vector3(origin.x - workingOrigin.x, origin.y - workingOrigin.y, origin.z - workingOrigin.z))
    }

    /**
     * The whole map as an affine transform to target coordinates relative to [workingOrigin]:
     * `localAffine(w).applyPoint(p) == toTarget(p) − w` (to rounding). Keeping a working origin near the site keeps
     * projected (10⁶ m) or ECEF magnitudes out of the composed matrix.
     */
    public fun localAffine(workingOrigin: TargetPosition): Affine3 = horizontalPlacement(workingOrigin) * unitsAndAxes()

    /** Geographic position of a model point, or the reason it cannot be given. */
    public abstract fun toGeodetic(modelPoint: Vector3): GeodeticResult

    /** Model in a projected CRS. [origin] is (easting, northing, height) in metres; [interpretation] says what model lengths are. */
    public class ProjectedGrid(
        model: ModelFrame,
        public val crsId: String,
        public val projection: SpcsProjection?,
        public val frame: FrameEpoch,
        override val origin: TargetPosition,
        rotationRad: Double,
        horizontalScale: Double,
        public val interpretation: LengthInterpretation,
        vertical: VerticalReference,
        provenance: GeoreferenceProvenance,
    ) : ModelGeoreferencing(model, rotationRad, horizontalScale, vertical, provenance) {
        init { require(crsId.isNotBlank()) { "CRS identifier is required" } }

        override fun toGeodetic(modelPoint: Vector3): GeodeticResult {
            val p = projection ?: return GeodeticResult.Unavailable("No projection definition for $crsId")
            val v = vertical as? VerticalReference.Ellipsoidal
                ?: return GeodeticResult.Unavailable("Heights are not ellipsoidal; a geoid model would be required")
            val t = toTarget(modelPoint)
            val (lat, lon) = ProjectionMethod.inverse(p, t.x, t.y)
                ?: return GeodeticResult.Unavailable("GeoKit has no inverse for ${p.method}")
            return GeodeticResult.Value(GeodeticPosition(lat, lon, t.z), frame, v.ellipsoid)
        }

        public companion object {
            /**
             * A model drawn at ground scale (true lengths) placed on a projected grid: the horizontal scale is the
             * combined grid factor, so model lengths × factor = grid lengths about the origin.
             */
            public fun groundModel(model: ModelFrame, crsId: String, projection: SpcsProjection?, frame: FrameEpoch,
                                   origin: TargetPosition, rotationRad: Double, factor: GridGroundScale,
                                   vertical: VerticalReference, provenance: GeoreferenceProvenance): ProjectedGrid =
                ProjectedGrid(model, crsId, projection, frame, origin, rotationRad, factor.combinedFactor, LengthInterpretation.GROUND, vertical, provenance)
        }
    }

    /** Model in east/north/up about a geodetic origin. [origin] is (0, 0, 0) by definition; height offsets go in the model. */
    public class LocalTangentPlane(
        model: ModelFrame,
        public val originGeodetic: GeodeticPosition,
        public val ellipsoid: Ellipsoid,
        public val frame: FrameEpoch,
        rotationRad: Double,
        provenance: GeoreferenceProvenance,
    ) : ModelGeoreferencing(model, rotationRad, 1.0, VerticalReference.Ellipsoidal(ellipsoid), provenance) {
        init {
            require(originGeodetic.latDeg.isFinite() && abs(originGeodetic.latDeg) <= 90.0) { "Origin latitude out of range" }
            require(originGeodetic.lonDeg.isFinite() && originGeodetic.heightM.isFinite()) { "Origin must be finite" }
        }
        override val origin: TargetPosition = TargetPosition(0.0, 0.0, 0.0)
        private val enu = LocalEnu(originGeodetic.latDeg, originGeodetic.lonDeg, originGeodetic.heightM, ellipsoid)

        override fun toGeodetic(modelPoint: Vector3): GeodeticResult {
            val t = toTarget(modelPoint)
            return GeodeticResult.Value(enu.toGeodetic(t.x, t.y, t.z), frame, ellipsoid)
        }

        /** Model point for a geodetic position in the same frame. */
        public fun fromGeodetic(p: GeodeticPosition): Vector3 {
            val e = enu.toEnu(p.latDeg, p.lonDeg, p.heightM)
            return toModel(TargetPosition(e[0], e[1], e[2]))
        }

        public companion object {
            /** Origin given in ECEF (metres) on [ellipsoid]; converted to geodetic once. */
            public fun fromEcefOrigin(model: ModelFrame, xM: Double, yM: Double, zM: Double, ellipsoid: Ellipsoid,
                                      frame: FrameEpoch, rotationRad: Double, provenance: GeoreferenceProvenance): LocalTangentPlane =
                LocalTangentPlane(model, ellipsoid.fromEcef(xM, yM, zM), ellipsoid, frame, rotationRad, provenance)
        }
    }

    /** Model in a site grid. [origin] is the site coordinates of the model origin; [siteDescription] names the grid. */
    public class LocalEngineering(
        model: ModelFrame,
        public val siteDescription: String,
        override val origin: TargetPosition,
        rotationRad: Double,
        horizontalScale: Double,
        vertical: VerticalReference,
        provenance: GeoreferenceProvenance,
    ) : ModelGeoreferencing(model, rotationRad, horizontalScale, vertical, provenance) {
        init { require(siteDescription.isNotBlank()) { "Name the site coordinate system" } }
        override fun toGeodetic(modelPoint: Vector3): GeodeticResult =
            GeodeticResult.Unavailable("A local engineering grid has no stated relation to geodetic coordinates")
    }

    public companion object {
        /**
         * θ from the direction of the model x′ axis in target coordinates (IFC `XAxisAbscissa`, `XAxisOrdinate`). The pair
         * need not be unit length but must not be zero.
         */
        public fun rotationFromXAxis(abscissa: Double, ordinate: Double): Double {
            require(abscissa.isFinite() && ordinate.isFinite()) { "Axis direction must be finite" }
            require(hypot(abscissa, ordinate) > 0.0) { "Axis direction must be nonzero" }
            return atan2(ordinate, abscissa)
        }
    }
}

/** Whether model lengths are grid lengths or ground (true horizontal) lengths. */
public enum class LengthInterpretation { GRID, GROUND }

/** A geographic position with its frame and ellipsoid, or why none can be given. */
public sealed class GeodeticResult {
    public class Value(public val position: GeodeticPosition, public val frame: FrameEpoch, public val ellipsoid: Ellipsoid) : GeodeticResult()
    public class Unavailable(public val reason: String) : GeodeticResult()
}
