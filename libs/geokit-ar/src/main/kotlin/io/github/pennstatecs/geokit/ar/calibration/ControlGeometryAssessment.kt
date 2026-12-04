package io.github.pennstatecs.geokit.ar.calibration

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pre-solve assessment of control-point geometry for a requested registration model.
 *
 * Only the **source** coordinates (model frame, compatible right-handed Cartesian metres) and the relative weights are
 * used: geometry, not residuals. The assessment is the same for any proper rotation of the network, so it may be run
 * before targets are known to agree.
 *
 * **Linear model.** Each control contributes three coordinate observations. Around the weighted source centroid c with
 * weighted RMS radius ρ, the per-control design block is `Aᵢ = [I₃ | Bᵢ]` with uᵢ = (aᵢ − c)/ρ and
 * - translation: no Bᵢ (3 parameters);
 * - heading: Bᵢ = (−uᵢ,N, uᵢ,E, 0)ᵀ scaled by ρ/ρₕ (rotation about up; ρₕ the horizontal RMS radius; 4 parameters);
 * - rigid: Bᵢ = −[uᵢ]× (small rotation vector; 6 parameters);
 * - similarity: Bᵢ = [−[uᵢ]× | uᵢ] (rotation and uniform scale; 7 parameters).
 *
 * With normalized weights ωᵢ = wᵢ/Σw the information matrix N = Σ ωᵢ AᵢᵀAᵢ is block-diagonal: Σ ωᵢ uᵢ = 0 removes the
 * translation coupling, and [u]×ᵀu = 0 removes the rotation–scale coupling. Its translation block is I₃, the heading
 * entry and the similarity scale entry are exactly 1, and the rotation block is T/ρ² with T the rotational inertia
 * tensor (eigenvalues 1 − λₖ/ρ² for principal second moments λₖ, between 0 and 1). So
 * [relativeConditioning][Assessment.relativeConditioning] equals the smallest normalized rotational information:
 * 2/3 for an isotropic network, ½ for a square or any planar network with equal principal spreads, 0 for collinear
 * controls; 1 for translation and for an observable heading. Diagnostics derived from N:
 * - **Identifiability**: N is numerically singular (λmin ≤ 1e-12 λmax) — the requested parameters cannot be determined.
 * - **Conditioning**: λmin/λmax of N, dimensionless; 1 for translation and for an observable heading.
 * - **Local redundancy** (Baarda reliability): Rᵢ = I₃ − ωᵢ Aᵢ N⁻¹ Aᵢᵀ. Its smallest eigenvalue in [0, 1] is the fraction
 *   of an error at control i, in its worst direction, that remains visible in the residuals. Zero marks a *critical*
 *   control: removing it makes the model unidentifiable and its errors are absorbed entirely by the fit.
 *   Σᵢ tr(I₃ − Rᵢ) = number of parameters.
 * - **Prediction amplification** at a point x: √(tr(A(x) N⁻¹ A(x)ᵀ)/3), the RMS standard deviation of the predicted
 *   position relative to its value at the weighted centroid, for independent isotropic observation errors with the
 *   stated relative weights. Like a dilution of precision it describes geometry only; it is ≥ 1 and grows with
 *   extrapolation.
 *
 * Descriptive spatial measures (principal spreads, nearest neighbours, convex-hull coverage, azimuth gap) complement N.
 * No measure here proves survey accuracy; residuals at independent check points remain necessary. Thresholds in
 * [Criteria] are caller policy with documented defaults, not surveying standards.
 */
public object ControlGeometryAssessment {
    /** Requested registration model. Each has different identifiability requirements. */
    public enum class Model(public val parameterCount: Int, public val minimumControls: Int) {
        TRANSLATION(3, 1), HEADING(4, 2), RIGID(6, 3), SIMILARITY(7, 3)
    }

    /** Overall geometric classification for the requested [Model], most severe first. [ADEQUATE] means only that no
     * configured geometry finding applies; it is not an accuracy statement. */
    public enum class Classification { UNSOLVABLE, POORLY_CONDITIONED, WEAK, ADEQUATE }

    /** Geometry findings. Severity is implied by [Classification]; ids identify the controls concerned. */
    public enum class FindingType(public val classification: Classification) {
        /** Fewer controls than the model's minimum. */
        TOO_FEW_CONTROLS(Classification.UNSOLVABLE),
        /** Enough controls but the information matrix is singular: coincident controls, no horizontal separation for
         * heading, or collinear controls for rigid and similarity models. */
        UNIDENTIFIABLE(Classification.UNSOLVABLE),
        /** λmin/λmax below [Criteria.minRelativeConditioning]. */
        POOR_CONDITIONING(Classification.POORLY_CONDITIONED),
        /** Exactly determined (3n = parameters): the fit reproduces any errors and residuals cannot reveal them. */
        NO_REDUNDANCY(Classification.WEAK),
        /** A control whose removal makes the model unidentifiable; its errors are invisible in the residuals. */
        CRITICAL_CONTROL(Classification.WEAK),
        /** Local redundancy below [Criteria.minLocalRedundancy]: errors at these controls are mostly absorbed. */
        WEAKLY_CONTROLLED(Classification.WEAK),
        /** Model footprint prediction amplification above [Criteria.maxFootprintAmplification]. */
        FOOTPRINT_EXTRAPOLATION(Classification.WEAK),
        /** Some footprint points are horizontally outside the fit-control convex hull. */
        FOOTPRINT_OUTSIDE_CONTROL(Classification.WEAK),
        /** Largest azimuth gap of fit controls around the footprint (or fit) centre exceeds [Criteria.maxAzimuthGapDeg]. */
        ONE_SIDED_DISTRIBUTION(Classification.WEAK),
        /** No independent check controls: fit quality cannot be validated. */
        NO_CHECK_CONTROLS(Classification.WEAK),
        /** Similarity only: planar source controls leave handedness unresolved; reflections cannot be detected. */
        PLANAR_HANDEDNESS_UNRESOLVED(Classification.WEAK),
        /** Controls closer than [Criteria.clusterFraction] of the network extent to a neighbour (informational). */
        CLUSTERED_CONTROLS(Classification.ADEQUATE),
        /** Distinct ids with identical source coordinates: they add weight but no geometry (informational). */
        DUPLICATE_COORDINATES(Classification.ADEQUATE),
        /** Checks outside the fit hull test extrapolation; this is useful evidence, not a defect (informational). */
        CHECKS_OUTSIDE_FIT_HULL(Classification.ADEQUATE),
    }

    public class Finding internal constructor(public val type: FindingType, ids: List<String>) {
        public val ids: List<String> = java.util.Collections.unmodifiableList(ArrayList(ids))
        override fun toString(): String = if (ids.isEmpty()) type.name else "${type.name}$ids"
    }

    /** Actionable advice, keyed for app-side wording. [ids] name the controls the advice refers to, if any. */
    public enum class RecommendationType {
        ADD_FIT_CONTROL, ADD_CONTROL_OFF_LINE, INCREASE_HORIZONTAL_SEPARATION, ADD_HEIGHT_VARIATION,
        ADD_CHECK_CONTROL, ADD_CONTROL_AWAY_FROM_CLUSTER, ADD_REDUNDANT_CONTROL_NEAR, DISTRIBUTE_ACROSS_MODEL,
        AVOID_SINGLE_EDGE,
    }

    public class Recommendation internal constructor(public val type: RecommendationType, ids: List<String>) {
        public val ids: List<String> = java.util.Collections.unmodifiableList(ArrayList(ids))
        override fun toString(): String = if (ids.isEmpty()) type.name else "${type.name}$ids"
    }

    /** Caller policy. Defaults are conventions, not standards:
     * @param minRelativeConditioning 0.01: the weakest rotation lever arm is 10 % of the strongest.
     * @param minLocalRedundancy 0.3: the geodetic reliability rule of thumb that at least ~30 % of an observation error
     *   should appear in its residual.
     * @param maxFootprintAmplification 2.0: footprint prediction scatter at most twice that at the control centroid
     *   (for a heading fit about three horizontal RMS radii from the centroid).
     * @param maxAzimuthGapDeg 180: controls on only one side of the footprint centre.
     * @param clusterFraction 0.05 of the largest pairwise fit-control distance.
     */
    public data class Criteria(
        val minRelativeConditioning: Double = 0.01,
        val minLocalRedundancy: Double = 0.3,
        val maxFootprintAmplification: Double = 2.0,
        val maxAzimuthGapDeg: Double = 180.0,
        val clusterFraction: Double = 0.05,
    ) {
        init {
            require(minRelativeConditioning in 0.0..1.0 && minLocalRedundancy in 0.0..1.0)
            require(maxFootprintAmplification.isFinite() && maxFootprintAmplification >= 1.0)
            require(maxAzimuthGapDeg in 0.0..360.0 && clusterFraction in 0.0..1.0)
        }
    }

    /** Per-control geometric influence. [localRedundancy] and [leverage] are null when the model is unidentifiable. */
    public class ControlInfluence internal constructor(
        public val id: String,
        /** tr(ωᵢ Aᵢ N⁻¹ Aᵢᵀ): parameters absorbed by this control (sum over controls = parameter count). */
        public val leverage: Double?,
        /** Smallest eigenvalue of Rᵢ in [0, 1]; see class documentation. */
        public val localRedundancy: Double?,
        /** Distance to the nearest other fit control, metres (null for a single control). */
        public val nearestNeighbourM: Double?,
    )

    public class Assessment internal constructor(
        public val model: Model,
        public val classification: Classification,
        public val fitCount: Int,
        public val checkCount: Int,
        /** (Σw)²/Σw². */
        public val effectiveFitCount: Double,
        /** 3n − parameters (negative when too few controls). */
        public val redundancy: Int,
        /** Weighted principal RMS spreads of the fit sources about the centroid, descending, metres. */
        principalSpreadsM: DoubleArray,
        /** Weighted horizontal RMS radius ρₕ about the centroid, metres. */
        public val horizontalRmsRadiusM: Double,
        /** Weighted RMS of the up coordinate about the centroid, metres. */
        public val verticalSpreadM: Double,
        /** λmin/λmax of N; null when there are too few controls. 0 when singular. */
        public val relativeConditioning: Double?,
        influence: List<ControlInfluence>,
        /** Largest prediction amplification over the supplied footprint; null without footprint or when unsolvable. */
        public val maxFootprintAmplification: Double?,
        /** Largest prediction amplification over the check sources; null without checks or when unsolvable. */
        public val maxCheckAmplification: Double?,
        /** Fraction of footprint points outside the horizontal fit hull; null without footprint or a meaningful hull. */
        public val footprintOutsideFraction: Double?,
        /** Largest azimuth gap of fit controls around the footprint centre (or fit centroid), degrees; null if < 2. */
        public val largestAzimuthGapDeg: Double?,
        findings: List<Finding>,
        recommendations: List<Recommendation>,
    ) {
        private val spreads = principalSpreadsM.copyOf()
        public fun principalSpreadsM(): DoubleArray = spreads.copyOf()
        public val influence: List<ControlInfluence> = java.util.Collections.unmodifiableList(ArrayList(influence))
        public val findings: List<Finding> = java.util.Collections.unmodifiableList(ArrayList(findings))
        public val recommendations: List<Recommendation> =
            java.util.Collections.unmodifiableList(ArrayList(recommendations))
        /** True unless the model cannot be determined from these fit controls. */
        public val solvable: Boolean get() = classification != Classification.UNSOLVABLE
        public fun has(type: FindingType): Boolean = findings.any { it.type == type }
    }

    /**
     * @param fit controls used in the solve (source coordinates and relative weights are used).
     * @param check independent check controls; ids must not overlap [fit].
     * @param footprint representative model points in the source frame (for example bounding-box corners or hull
     *   vertices), used for extrapolation measures. Empty to skip.
     */
    public fun assess(
        model: Model,
        fit: List<ControlPoint>,
        check: List<ControlPoint> = emptyList(),
        footprint: List<CalibrationPoint> = emptyList(),
        criteria: Criteria = Criteria(),
    ): Assessment {
        require(fit.isNotEmpty()) { "At least one fit control is required" }
        requireIndependentControlIds(fit, check)
        val findings = ArrayList<Finding>()
        val advice = LinkedHashMap<RecommendationType, MutableList<String>>()
        fun advise(type: RecommendationType, ids: List<String> = emptyList()) {
            advice.getOrPut(type) { ArrayList() }.addAll(ids.filterNot { it in advice[type].orEmpty() })
        }

        val w = registrationWeights(fit)
        val total = w.sum()
        val omega = DoubleArray(fit.size) { w[it] / total }
        val effective = total * total / w.sumOf { it * it }

        // Centre near the site first: subtract the first source to avoid cancellation with large coordinates.
        val origin = fit.first().source
        fun rel(p: CalibrationPoint) = doubleArrayOf(p.eastM - origin.eastM, p.northM - origin.northM, p.upM - origin.upM)
        val raw = fit.map { rel(it.source) }
        val mean = DoubleArray(3) { k -> raw.indices.sumOf { omega[it] * raw[it][k] } }
        val centred = raw.map { p -> DoubleArray(3) { p[it] - mean[it] } }
        val cov = DoubleArray(9) { k -> centred.indices.sumOf { omega[it] * centred[it][k / 3] * centred[it][k % 3] } }
        require(cov.all(Double::isFinite)) { "Control coordinates overflow" }
        val spreadEigen = symmetricEigen(cov, 3).first.map { sqrt(max(0.0, it)) }.toDoubleArray()
        val rho = sqrt(max(0.0, cov[0] + cov[4] + cov[8]))
        val rhoH = sqrt(max(0.0, cov[0] + cov[4]))
        val vertical = sqrt(max(0.0, cov[8]))

        // Nearest neighbours, duplicates and clusters (unweighted spatial description).
        val (nearest, extent) = neighbours(centred)
        val duplicates = fit.indices.filter { nearest[it] == 0.0 }.map { fit[it].id }
        if (duplicates.isNotEmpty()) findings += Finding(FindingType.DUPLICATE_COORDINATES, duplicates)
        val clustered = if (extent > 0.0)
            fit.indices.filter { nearest[it] > 0.0 && nearest[it] < criteria.clusterFraction * extent }.map { fit[it].id }
        else emptyList()
        if (clustered.isNotEmpty()) findings += Finding(FindingType.CLUSTERED_CONTROLS, clustered)

        // Information matrix in normalized parameters.
        val p = model.parameterCount
        val enough = fit.size >= model.minimumControls
        val redundancy = 3 * fit.size - p
        val scaleH = if (rhoH > 0.0) rho / rhoH else 0.0
        fun design(u: DoubleArray) = design(model, u, scaleH)
        val units = if (rho > 0.0) centred.map { c -> DoubleArray(3) { c[it] / rho } } else centred.map { DoubleArray(3) }
        val n = information(model, units, omega, scaleH)
        val (eigenvalues, vectors) = symmetricEigen(n, p)
        val lmax = eigenvalues.first()
        val lmin = eigenvalues.last()
        val singular = !(lmax > 0.0) || lmin <= 1e-12 * lmax ||
            (model != Model.TRANSLATION && !(rho > 1e-12 * magnitude(fit)))
        val conditioning = if (!enough) null else if (singular) 0.0 else lmin / lmax

        // Pseudo-inverse is only used when the model is identifiable.
        val inverse = if (singular || !enough) null else DoubleArray(p * p) { k ->
            val r = k / p; val s = k % p
            (0 until p).sumOf { e -> vectors[r * p + e] * vectors[s * p + e] / eigenvalues[e] }
        }
        fun projected(a: Array<DoubleArray>, inv: DoubleArray) = projected(a, inv, p)
        fun amplification(point: CalibrationPoint): Double? {
            val inv = inverse ?: return null
            if (!(rho > 0.0)) return 1.0
            val q = rel(point)
            val u = DoubleArray(3) { (q[it] - mean[it]) / rho }
            val h = projected(design(u), inv)
            return sqrt(max(0.0, (h[0] + h[4] + h[8]) / 3.0)).takeIf { it.isFinite() }
        }

        val influence = fit.indices.map { i ->
            val inv = inverse
            var leverage: Double? = null
            var local: Double? = null
            if (inv != null) {
                val h = projected(design(units[i]), inv).also { m -> for (k in 0..8) m[k] *= omega[i] }
                leverage = h[0] + h[4] + h[8]
                val residualBlock = DoubleArray(9) { k -> (if (k % 4 == 0) 1.0 else 0.0) - h[k] }
                local = symmetricEigen(residualBlock, 3).first.last().coerceIn(0.0, 1.0)
            }
            ControlInfluence(fit[i].id, leverage, local, nearest[i].takeIf { it.isFinite() })
        }

        when {
            !enough -> {
                findings += Finding(FindingType.TOO_FEW_CONTROLS, emptyList())
                advise(RecommendationType.ADD_FIT_CONTROL)
            }
            singular -> {
                findings += Finding(FindingType.UNIDENTIFIABLE, emptyList())
                when (model) {
                    Model.TRANSLATION -> advise(RecommendationType.ADD_FIT_CONTROL)
                    Model.HEADING -> advise(RecommendationType.INCREASE_HORIZONTAL_SEPARATION)
                    else -> if (rho > 0.0) advise(RecommendationType.ADD_CONTROL_OFF_LINE)
                        else advise(RecommendationType.INCREASE_HORIZONTAL_SEPARATION)
                }
            }
            else -> {
                if (conditioning!! < criteria.minRelativeConditioning) {
                    findings += Finding(FindingType.POOR_CONDITIONING, emptyList())
                    // An elongated network needs controls off its dominant line. If the weakest direction of N is a
                    // rotation about a horizontal axis and the network is flat, height variation also helps.
                    val weak = DoubleArray(p) { vectors[it * p + p - 1] }
                    val elongated = spreadEigen[1] < 0.1 * spreadEigen[0]
                    val horizontalAxis = p >= 6 && hypot(weak[3], weak[4]) > abs(weak[5]) && vertical < 0.1 * rhoH
                    if (elongated || !horizontalAxis) advise(RecommendationType.ADD_CONTROL_OFF_LINE)
                    if (horizontalAxis) advise(RecommendationType.ADD_HEIGHT_VARIATION)
                }
                if (redundancy <= 0) {
                    findings += Finding(FindingType.NO_REDUNDANCY, emptyList())
                    advise(RecommendationType.ADD_FIT_CONTROL)
                } else {
                    val critical = influence.filter { (it.localRedundancy ?: 1.0) <= 1e-9 }.map { it.id }
                    if (critical.isNotEmpty()) {
                        findings += Finding(FindingType.CRITICAL_CONTROL, critical)
                        advise(RecommendationType.ADD_REDUNDANT_CONTROL_NEAR, critical)
                    }
                    val weakIds = influence.filter {
                        val r = it.localRedundancy ?: 1.0
                        r > 1e-9 && r < criteria.minLocalRedundancy
                    }.map { it.id }
                    if (weakIds.isNotEmpty()) {
                        findings += Finding(FindingType.WEAKLY_CONTROLLED, weakIds)
                        advise(RecommendationType.ADD_REDUNDANT_CONTROL_NEAR, weakIds)
                    }
                }
                if (model == Model.SIMILARITY && spreadEigen[2] <= 1e-6 * spreadEigen[0]) {
                    findings += Finding(FindingType.PLANAR_HANDEDNESS_UNRESOLVED, emptyList())
                    advise(RecommendationType.ADD_HEIGHT_VARIATION)
                }
            }
        }

        if (check.isEmpty()) {
            findings += Finding(FindingType.NO_CHECK_CONTROLS, emptyList())
            advise(RecommendationType.ADD_CHECK_CONTROL)
        } else {
            val coverage = HorizontalControlCoverage.coverage(fit.map { it.source }, check.map { it.source })
            val outside = coverage?.second?.withIndex()?.filter { it.value }?.map { check[it.index].id }.orEmpty()
            if (outside.isNotEmpty()) findings += Finding(FindingType.CHECKS_OUTSIDE_FIT_HULL, outside)
        }
        val checkAmplification = if (check.isEmpty()) null
            else check.map { amplification(it.source) }.let { v -> if (v.any { it == null }) null else v.maxOf { it!! } }

        var footprintAmplification: Double? = null
        var outsideFraction: Double? = null
        if (footprint.isNotEmpty()) {
            footprintAmplification = footprint.map { amplification(it) }
                .let { v -> if (v.any { it == null }) null else v.maxOf { it!! } }
            if (footprintAmplification != null && footprintAmplification > criteria.maxFootprintAmplification) {
                findings += Finding(FindingType.FOOTPRINT_EXTRAPOLATION, emptyList())
                advise(RecommendationType.DISTRIBUTE_ACROSS_MODEL)
            }
            outsideFraction = HorizontalControlCoverage.coverage(fit.map { it.source }, footprint)
                ?.second?.let { flags -> flags.count { it }.toDouble() / flags.size }
            if (outsideFraction != null && outsideFraction > 0.0) {
                findings += Finding(FindingType.FOOTPRINT_OUTSIDE_CONTROL, emptyList())
                advise(RecommendationType.DISTRIBUTE_ACROSS_MODEL)
            }
        }

        // Azimuth gap around the footprint centre when given (the area the registration must serve), else the centroid.
        val centre = if (footprint.isEmpty()) mean.copyOf() else {
            val f = footprint.map(::rel)
            DoubleArray(3) { k -> f.sumOf { it[k] } / f.size }
        }
        val azimuths = raw.mapNotNull { q ->
            val e = q[0] - centre[0]; val nn = q[1] - centre[1]
            if (hypot(e, nn) <= 1e-9 * max(1.0, rhoH)) null else Math.toDegrees(atan2(e, nn)).let { if (it < 0) it + 360 else it }
        }.sorted()
        val gap = if (azimuths.size < 2) null
            else (azimuths.zipWithNext { a, b -> b - a } + (azimuths.first() + 360 - azimuths.last())).max()
        if (gap != null && gap > criteria.maxAzimuthGapDeg && model != Model.TRANSLATION &&
            findings.none { it.type.classification == Classification.UNSOLVABLE }) {
            findings += Finding(FindingType.ONE_SIDED_DISTRIBUTION, emptyList())
            advise(RecommendationType.AVOID_SINGLE_EDGE)
        }
        if (clustered.isNotEmpty() && findings.any { it.type == FindingType.WEAKLY_CONTROLLED ||
                it.type == FindingType.POOR_CONDITIONING || it.type == FindingType.FOOTPRINT_EXTRAPOLATION })
            advise(RecommendationType.ADD_CONTROL_AWAY_FROM_CLUSTER, clustered)

        val classification = findings.minOfOrNull { it.type.classification.ordinal }
            ?.let { Classification.entries[it] } ?: Classification.ADEQUATE
        return Assessment(model, classification, fit.size, check.size, effective, redundancy, spreadEigen, rhoH,
            vertical, conditioning, influence, footprintAmplification, checkAmplification, outsideFraction, gap,
            findings, advice.map { (type, ids) -> Recommendation(type, ids) })
    }

    // Kept out of [assess] so that each piece stays small enough for the JIT to compile: one large method containing
    // all of them ran interpreted on HotSpot (measured 4-7x slower).

    /** Nearest-neighbour distance per point and the largest pairwise distance. O(n²): squared distances on primitive
     * arrays with one sqrt per point; a pair whose squared distance overflows or underflows is measured exactly. */
    private fun neighbours(centred: List<DoubleArray>): Pair<DoubleArray, Double> {
        val size = centred.size
        val xs = DoubleArray(size) { centred[it][0] }
        val ys = DoubleArray(size) { centred[it][1] }
        val zs = DoubleArray(size) { centred[it][2] }
        val nearestSq = DoubleArray(size) { Double.POSITIVE_INFINITY }
        val nearestExact = DoubleArray(size) { Double.POSITIVE_INFINITY }
        var extentSq = 0.0
        var extentExact = 0.0
        for (i in 0 until size) {
            val xi = xs[i]; val yi = ys[i]; val zi = zs[i]
            for (j in i + 1 until size) {
                val dx = xi - xs[j]; val dy = yi - ys[j]; val dz = zi - zs[j]
                val d2 = dx * dx + dy * dy + dz * dz
                if (d2 >= 1e-280 && d2 < Double.POSITIVE_INFINITY) {
                    if (d2 < nearestSq[i]) nearestSq[i] = d2
                    if (d2 < nearestSq[j]) nearestSq[j] = d2
                    if (d2 > extentSq) extentSq = d2
                } else {
                    val d = euclidean(dx, dy, dz)
                    if (d < nearestExact[i]) nearestExact[i] = d
                    if (d < nearestExact[j]) nearestExact[j] = d
                    if (d > extentExact) extentExact = d
                }
            }
        }
        val nearest = DoubleArray(size) { minOf(nearestExact[it], sqrt(nearestSq[it])) }
        return nearest to max(extentExact, sqrt(extentSq))
    }

    private fun design(model: Model, u: DoubleArray, scaleH: Double): Array<DoubleArray> {
        val p = model.parameterCount
        return Array(3) { row ->
            DoubleArray(p) { col ->
                when {
                    col < 3 -> if (col == row) 1.0 else 0.0
                    model == Model.HEADING -> when (row) { 0 -> -u[1] * scaleH; 1 -> u[0] * scaleH; else -> 0.0 }
                    col < 6 -> skewColumn(u, row, col - 3)
                    else -> u[row]
                }
            }
        }
    }

    private fun information(model: Model, units: List<DoubleArray>, omega: DoubleArray, scaleH: Double): DoubleArray {
        val p = model.parameterCount
        val n = DoubleArray(p * p)
        for (i in units.indices) {
            val a = design(model, units[i], scaleH)
            for (r in 0 until p) for (s in 0 until p) n[r * p + s] += omega[i] * (a[0][r] * a[0][s] + a[1][r] * a[1][s] + a[2][r] * a[2][s])
        }
        return n
    }

    /** A N⁻¹ Aᵀ (3×3, row-major) for a 3×p design block. */
    private fun projected(a: Array<DoubleArray>, inv: DoubleArray, p: Int) = DoubleArray(9) { k ->
        val r = k / 3; val s = k % 3
        var sum = 0.0
        for (x in 0 until p) for (y in 0 until p) sum += a[r][x] * inv[x * p + y] * a[s][y]
        sum
    }

    /** Column c of −[u]×, row r. −[u]× δθ = δθ × u gives the displacement of u under a small rotation δθ. */
    private fun skewColumn(u: DoubleArray, r: Int, c: Int): Double {
        // [u]× = [[0,-u2,u1],[u2,0,-u0],[-u1,u0,0]]
        val m = when (r * 3 + c) {
            1 -> -u[2]; 2 -> u[1]; 3 -> u[2]; 5 -> -u[0]; 6 -> -u[1]; 7 -> u[0]; else -> 0.0
        }
        return -m
    }

    private fun magnitude(points: List<ControlPoint>) =
        max(1.0, points.maxOf { maxOf(abs(it.source.eastM), abs(it.source.northM), abs(it.source.upM)) }) * 1e-4
}

/** Cyclic Jacobi eigen-decomposition of a small symmetric row-major n×n matrix. Eigenvalues descending; eigenvector e
 * is column e of the returned row-major matrix. Deterministic. */
/**
 * Euclidean norm. Plain sqrt of the sum of squares is several times faster than nested [hypot] on the JVM and matters in
 * O(n²) neighbour searches; it can lose accuracy only when squares overflow or underflow, where [hypot] is used instead.
 */
internal fun euclidean(dx: Double, dy: Double, dz: Double): Double {
    val squares = dx * dx + dy * dy + dz * dz
    return if (squares.isFinite() && squares > 1e-280) sqrt(squares) else hypot(hypot(dx, dy), dz)
}

internal fun symmetricEigen(input: DoubleArray, n: Int): Pair<DoubleArray, DoubleArray> {
    require(input.size == n * n && input.all(Double::isFinite))
    val scale = input.maxOf { abs(it) }
    val v = DoubleArray(n * n) { if (it % (n + 1) == 0) 1.0 else 0.0 }
    if (scale == 0.0) return DoubleArray(n) to v
    val a = DoubleArray(n * n) { input[it] / scale }
    repeat(100) {
        var off = 0.0
        for (i in 0 until n) for (j in i + 1 until n) off += a[i * n + j] * a[i * n + j]
        if (off <= 1e-34) return sorted(a, v, n, scale)
        for (pp in 0 until n) for (q in pp + 1 until n) {
            val x = a[pp * n + q]
            if (x == 0.0) continue
            val theta = 0.5 * atan2(2 * x, a[q * n + q] - a[pp * n + pp])
            val c = cos(theta); val s = sin(theta)
            val apl = a[pp * n + pp]; val aql = a[q * n + q]
            for (k in 0 until n) if (k != pp && k != q) {
                val kp = a[k * n + pp]; val kq = a[k * n + q]
                a[k * n + pp] = c * kp - s * kq; a[pp * n + k] = a[k * n + pp]
                a[k * n + q] = s * kp + c * kq; a[q * n + k] = a[k * n + q]
            }
            a[pp * n + pp] = c * c * apl - 2 * c * s * x + s * s * aql
            a[q * n + q] = s * s * apl + 2 * c * s * x + c * c * aql
            a[pp * n + q] = 0.0; a[q * n + pp] = 0.0
            for (k in 0 until n) {
                val kp = v[k * n + pp]; val kq = v[k * n + q]
                v[k * n + pp] = c * kp - s * kq; v[k * n + q] = s * kp + c * kq
            }
        }
    }
    error("Symmetric eigensolver did not converge")
}

private fun sorted(a: DoubleArray, v: DoubleArray, n: Int, scale: Double): Pair<DoubleArray, DoubleArray> {
    val order = (0 until n).sortedByDescending { a[it * n + it] }
    return DoubleArray(n) { a[order[it] * n + order[it]] * scale } to
        DoubleArray(n * n) { k -> v[(k / n) * n + order[k % n]] }
}
