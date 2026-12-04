package io.github.pennstatecs.geokit.tracking

import io.github.pennstatecs.geokit.geometry.RigidTransform3
import io.github.pennstatecs.geokit.geometry.Vector3
import kotlin.math.ln
import kotlin.math.sqrt

/**
 * A pose observed at [timeS] seconds (any monotonic clock). [segmentId] changes when the producer KNOWS tracking was
 * reset or relocalised (for example an AR session restart); poses of different segments are never compared.
 *
 * What the pose represents is the caller's choice, but drift analysis assumes the TRUE value is constant: typically
 * the observed pose of one fixed anchor or marker in the tracking frame, or a repeatedly estimated registration.
 */
public class TimedPose(public val timeS: Double, public val pose: RigidTransform3, public val segmentId: Int = 0) {
    init { require(timeS.isFinite()) { "Time must be finite" } }
}

/** Configurable thresholds. Defaults are illustrative starting points, not validated limits for any device. */
public class DriftThresholds(
    /** A single step moving more than this (metres) is a JUMP. */
    public val jumpTranslationM: Double = 0.05,
    /** A single step rotating more than this (degrees) is a JUMP. */
    public val jumpRotationDeg: Double = 2.0,
    /** A time step longer than this (seconds) is a GAP. */
    public val maxGapS: Double = 2.0,
    /** Rolling window length in seconds. */
    public val windowS: Double = 10.0,
    /** Minimum poses on each side of a change point. */
    public val minChangePointSegment: Int = 10,
    /** Change points searched per run, at most. */
    public val maxChangePoints: Int = 4,
    /** BIC penalty multiplier for change-point acceptance (larger: fewer change points). */
    public val changePointPenalty: Double = 1.0,
) {
    init {
        require(jumpTranslationM.isFinite() && jumpTranslationM > 0) { "Jump translation threshold must be positive" }
        require(jumpRotationDeg.isFinite() && jumpRotationDeg > 0) { "Jump rotation threshold must be positive" }
        require(maxGapS.isFinite() && maxGapS > 0) { "Gap threshold must be positive" }
        require(windowS.isFinite() && windowS > 0) { "Window must be positive" }
        require(minChangePointSegment >= 3) { "Change-point segments need at least three poses" }
        require(maxChangePoints >= 0) { "Change-point count must be non-negative" }
        require(changePointPenalty.isFinite() && changePointPenalty > 0) { "Penalty must be positive" }
    }
}

public enum class DriftEventKind {
    /** The producer changed [TimedPose.segmentId]. */
    DECLARED_RESET,
    /** A step exceeded a jump threshold without a declared reset (possibly an undeclared relocalisation). */
    JUMP,
    /** A time step exceeded [DriftThresholds.maxGapS]. */
    GAP,
    /** The drift rate changed within a run (detected statistically; see [DriftDiagnostics]). */
    CHANGE_POINT,
}

/** An event at pose [index] (the first pose after the event). Step values are from pose index − 1. */
public class DriftEvent internal constructor(
    public val kind: DriftEventKind,
    public val index: Int,
    public val timeS: Double,
    public val stepTranslationM: Double,
    public val stepRotationDeg: Double,
)

/**
 * A run of poses with no reset, jump or gap, [startIndex]..[endIndex] inclusive. Displacements are relative to the
 * run's first pose: translation in the tracking frame, rotation as the rotation vector of first⁻¹ · current.
 *
 * Rates are least-squares slopes of displacement against time (a constant-velocity drift model); [residualRmsM] is the
 * RMS translation about that line, a measure of jitter. Rates are null when the run has fewer than 3 poses.
 */
public class DriftRun internal constructor(
    public val startIndex: Int,
    public val endIndex: Int,
    public val startTimeS: Double,
    public val endTimeS: Double,
    public val translationRateMPerS: Double?,
    public val rotationRateDegPerS: Double?,
    public val residualRmsM: Double?,
    public val netTranslationM: Double,
    public val netRotationDeg: Double,
) {
    public val count: Int get() = endIndex - startIndex + 1
    public val durationS: Double get() = endTimeS - startTimeS
}

/** Rolling statistics over the window ending at pose [index], within its run. */
public class RollingDriftSample internal constructor(
    public val index: Int,
    public val timeS: Double,
    public val windowCount: Int,
    /** RMS distance of window translations from their mean (jitter plus drift within the window). */
    public val translationSpreadM: Double,
    /** Least-squares translation rate within the window; null with fewer than 3 poses or zero time span. */
    public val translationRateMPerS: Double?,
)

public class DriftReport internal constructor(
    public val thresholds: DriftThresholds,
    events: List<DriftEvent>,
    runs: List<DriftRun>,
    rolling: List<RollingDriftSample>,
) {
    public val events: List<DriftEvent> = java.util.Collections.unmodifiableList(ArrayList(events))
    public val runs: List<DriftRun> = java.util.Collections.unmodifiableList(ArrayList(runs))
    public val rolling: List<RollingDriftSample> = java.util.Collections.unmodifiableList(ArrayList(rolling))
    public fun events(kind: DriftEventKind): List<DriftEvent> = events.filter { it.kind == kind }
}

/**
 * Temporal drift diagnostics for a pose sequence that should be constant.
 *
 * 1. Times must strictly increase. Declared resets, gaps and jumps split the sequence into runs.
 * 2. Within each run, change points in the translation drift are found by binary segmentation of a piecewise-linear
 *    (constant velocity per piece) model. A split is accepted when n·ln(SSE₀/SSE₁) > penalty · 7 · ln n (BIC under
 *    independent Gaussian errors, 7 extra parameters: 3 slopes, 3 intercepts, 1 location). Real tracking errors are
 *    correlated, so treat change points as indications, not tests at a known significance level. Runs end at change
 *    points, so each run has one drift rate.
 * 3. Rolling statistics use a trailing time window, restricted to the run.
 *
 * Diagnostics describe self-consistency of the tracker over time. They cannot detect a constant offset, and a smooth
 * drift below the jump thresholds is reported as a rate, not as an error in any absolute sense.
 */
public object DriftDiagnostics {
    public fun analyze(poses: List<TimedPose>, thresholds: DriftThresholds = DriftThresholds()): DriftReport {
        require(poses.isNotEmpty()) { "No poses" }
        for (i in 1 until poses.size) require(poses[i].timeS > poses[i - 1].timeS) { "Times must strictly increase (index $i)" }
        val events = ArrayList<DriftEvent>()
        val breaks = ArrayList<Int>().apply { add(0) }
        for (i in 1 until poses.size) {
            val a = poses[i - 1]; val b = poses[i]
            val step = (b.pose.translation - a.pose.translation).norm
            val rot = Math.toDegrees(a.pose.rotation.angleTo(b.pose.rotation))
            val kind = when {
                a.segmentId != b.segmentId -> DriftEventKind.DECLARED_RESET
                b.timeS - a.timeS > thresholds.maxGapS -> DriftEventKind.GAP
                step > thresholds.jumpTranslationM || rot > thresholds.jumpRotationDeg -> DriftEventKind.JUMP
                else -> null
            }
            if (kind != null) { events.add(DriftEvent(kind, i, b.timeS, step, rot)); breaks.add(i) }
        }
        breaks.add(poses.size)
        val runs = ArrayList<DriftRun>(); val rolling = ArrayList<RollingDriftSample>()
        for (r in 0 until breaks.size - 1) {
            val start = breaks[r]; val end = breaks[r + 1] - 1
            val cps = ArrayList<Int>()
            changePoints(poses, start, end, thresholds, cps)
            cps.sort()
            for (c in cps) {
                val a = poses[c - 1]; val b = poses[c]
                events.add(DriftEvent(DriftEventKind.CHANGE_POINT, c, b.timeS, (b.pose.translation - a.pose.translation).norm,
                    Math.toDegrees(a.pose.rotation.angleTo(b.pose.rotation))))
            }
            val bounds = listOf(start) + cps + listOf(end + 1)
            for (k in 0 until bounds.size - 1) runs.add(run(poses, bounds[k], bounds[k + 1] - 1))
            rollingStats(poses, start, end, thresholds.windowS, rolling)
        }
        events.sortWith(compareBy<DriftEvent> { it.index }.thenBy { it.kind.ordinal })
        return DriftReport(thresholds, events, runs, rolling)
    }

    private fun run(p: List<TimedPose>, s: Int, e: Int): DriftRun {
        val first = p[s].pose
        val t0 = p[s].timeS
        val disp = (s..e).map { p[it].pose.translation - first.translation }
        val rv = (s..e).map { (first.rotation.inverse() * p[it].pose.rotation).rotationVector() }
        val times = DoubleArray(e - s + 1) { p[s + it].timeS - t0 }
        val tFit = if (times.size >= 3) LineFit(times, disp) else null
        val rFit = if (times.size >= 3) LineFit(times, rv) else null
        return DriftRun(s, e, p[s].timeS, p[e].timeS, tFit?.rate, rFit?.rate?.let { Math.toDegrees(it) },
            tFit?.let { sqrt(it.sse / times.size) }, disp.last().norm, Math.toDegrees(first.rotation.angleTo(p[e].pose.rotation)))
    }

    private fun rollingStats(p: List<TimedPose>, s: Int, e: Int, window: Double, out: MutableList<RollingDriftSample>) {
        var lo = s
        for (i in s..e) {
            while (p[i].timeS - p[lo].timeS > window) lo++
            val ref = p[lo].pose.translation
            val d = (lo..i).map { p[it].pose.translation - ref }
            val mean = d.fold(Vector3.ZERO) { acc, v -> acc + v } * (1.0 / d.size)
            val spread = sqrt(d.sumOf { (it - mean).let { q -> q.dot(q) } } / d.size)
            val times = DoubleArray(d.size) { p[lo + it].timeS - p[lo].timeS }
            val rate = if (d.size >= 3) LineFit(times, d).rate else null
            out.add(RollingDriftSample(i, p[i].timeS, d.size, spread, rate))
        }
    }

    /** Binary segmentation; adds accepted change-point indices (first pose of the new piece). */
    private fun changePoints(p: List<TimedPose>, s: Int, e: Int, th: DriftThresholds, out: MutableList<Int>) {
        val m = th.minChangePointSegment
        if (out.size >= th.maxChangePoints || e - s + 1 < 2 * m) return
        val first = p[s].pose.translation
        val n = e - s + 1
        val t = DoubleArray(n) { p[s + it].timeS - p[s].timeS }
        val y = Array(n) { p[s + it].pose.translation - first }
        // Prefix sums locate the split in O(n); their SSE carries cancellation error, so the acceptance test below
        // recomputes both models with two-pass fits.
        val prefix = Prefix(t, y)
        var bestApprox = Double.POSITIVE_INFINITY; var bestK = -1
        for (k in m..n - m) {
            val sse = prefix.sse(0, k) + prefix.sse(k, n)
            if (sse < bestApprox) { bestApprox = sse; bestK = k }
        }
        if (bestK < 0) return
        val yl = y.toList()
        val sse0 = LineFit(t, yl).sse
        val best = LineFit(t.copyOfRange(0, bestK), yl.subList(0, bestK)).sse + LineFit(t.copyOfRange(bestK, n), yl.subList(bestK, n)).sse
        val scale = y.maxOf { maxOf(kotlin.math.abs(it.x), kotlin.math.abs(it.y), kotlin.math.abs(it.z)) }
        val floor = n * (1e-12 * (scale + Double.MIN_VALUE)).let { it * it }
        if (sse0 <= floor) return   // the whole run is already a straight line to rounding
        val statistic = n * ln(sse0 / maxOf(best, floor))
        if (statistic <= th.changePointPenalty * 7 * ln(n.toDouble())) return
        out.add(s + bestK)
        changePoints(p, s, s + bestK - 1, th, out)
        changePoints(p, s + bestK, e, th, out)
    }

    /** Least-squares line per component of vector data against time; [rate] is |slope vector|. */
    private class LineFit(t: DoubleArray, y: List<Vector3>) {
        val rate: Double?; val sse: Double
        init {
            val n = t.size; val tm = t.average()
            val ym = y.fold(Vector3.ZERO) { a, v -> a + v } * (1.0 / n)
            var stt = 0.0; var sty = Vector3.ZERO
            for (i in 0 until n) { val dt = t[i] - tm; stt += dt * dt; sty += (y[i] - ym) * dt }
            val slope = if (stt > 0) sty * (1.0 / stt) else null
            rate = slope?.norm
            sse = (0 until n).sumOf { i -> val r = y[i] - ym - (slope ?: Vector3.ZERO) * (t[i] - tm); r.dot(r) }
        }
    }

    /** Prefix sums for O(1) SSE of a per-component line fit on [a, b). Times and values are run-relative. */
    private class Prefix(t: DoubleArray, y: Array<Vector3>) {
        private val n = t.size
        private val st = DoubleArray(n + 1); private val stt = DoubleArray(n + 1)
        private val sy = Array(3) { DoubleArray(n + 1) }; private val sty = Array(3) { DoubleArray(n + 1) }; private val syy = Array(3) { DoubleArray(n + 1) }
        init {
            for (i in 0 until n) {
                st[i + 1] = st[i] + t[i]; stt[i + 1] = stt[i] + t[i] * t[i]
                val c = doubleArrayOf(y[i].x, y[i].y, y[i].z)
                for (k in 0..2) { sy[k][i + 1] = sy[k][i] + c[k]; sty[k][i + 1] = sty[k][i] + t[i] * c[k]; syy[k][i + 1] = syy[k][i] + c[k] * c[k] }
            }
        }
        fun sse(a: Int, b: Int): Double {
            val m = (b - a).toDouble()
            val sT = st[b] - st[a]; val sTT = stt[b] - stt[a]
            val vT = sTT - sT * sT / m
            var total = 0.0
            for (k in 0..2) {
                val sY = sy[k][b] - sy[k][a]; val sTY = sty[k][b] - sty[k][a]; val sYY = syy[k][b] - syy[k][a]
                val vY = sYY - sY * sY / m; val cTY = sTY - sT * sY / m
                total += if (vT > 0) vY - cTY * cTY / vT else vY
            }
            return maxOf(total, 0.0)
        }
    }
}
