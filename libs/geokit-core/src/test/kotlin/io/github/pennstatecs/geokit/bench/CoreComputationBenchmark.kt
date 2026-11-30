package io.github.pennstatecs.geokit.bench

import io.github.pennstatecs.geokit.ellipsoid.Geodesic
import io.github.pennstatecs.geokit.projection.Utm
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import kotlin.math.abs

/**
 * Throughput and accuracy baseline for the coordinate operations the app performs most often.
 *
 * Skipped unless `BENCH_CORE_OUT` names an output CSV, so ordinary runs and CI are unaffected.
 * Desktop JVM only — these are library baselines, not Android numbers.
 *
 * Correctness is checked alongside speed on purpose: a fast transform that drifts is worse than a
 * slow one, and the brief is explicit that an incorrect implementation must not be optimised.
 */
class CoreComputationBenchmark {

    private fun pts(n: Int): List<Pair<Double, Double>> {
        var s = 123456789L
        fun r(): Double { s = s * 6364136223846793005L + 1442695040888963407L
                          return ((s ushr 11).toDouble() / (1L shl 53).toDouble()) }
        // Spread over the conterminous US, the app's working area.
        return (0 until n).map { 25.0 + r() * 24.0 to -125.0 + r() * 58.0 }
    }

    private fun <T> timed(reps: Int, warm: Int, body: (Int) -> T): Pair<Double, T?> {
        var last: T? = null
        repeat(warm) { last = body(it) }
        val t0 = System.nanoTime()
        repeat(reps) { last = body(it) }
        val ns = (System.nanoTime() - t0).toDouble()
        return (reps * 1e9 / ns) to last      // ops per second
    }

    @Test
    fun coordinateThroughputAndAccuracy() {
        val outPath = System.getenv("BENCH_CORE_OUT")
        assumeTrue("set BENCH_CORE_OUT to run", outPath != null)
        val out = File(outPath!!); out.parentFile?.mkdirs()
        val sb = StringBuilder("operation,ops_per_sec,ns_per_op,n,accuracy_note\n")
        fun row(op: String, ops: Double, n: Int, note: String) {
            sb.append("$op,${"%.0f".format(ops)},${"%.0f".format(1e9 / ops)},$n,$note\n")
            println("  ${op.padEnd(28)} ${"%,12.0f".format(ops)} ops/s  ${"%7.0f".format(1e9 / ops)} ns   $note")
        }

        val p = pts(100_000)

        // --- UTM forward -------------------------------------------------------------
        val (fwd, _) = timed(p.size, 20_000) { i -> val (la, lo) = p[i]; Utm.forward(la, lo) }
        // --- UTM round-trip accuracy --------------------------------------------------
        var worstM = 0.0
        for ((la, lo) in p.take(20_000)) {
            val u = Utm.forward(la, lo)
            val (la2, lo2) = Utm.inverse(u.eastingM, u.northingM, u.zone, if (la >= 0) 'N' else 'S')
            // Convert the angular error to metres conservatively (1 deg lat ~ 111.32 km).
            val dm = Geodesic.distanceM(la, lo, la2, lo2)
            if (dm > worstM) worstM = dm
        }
        row("utm_forward", fwd, p.size, "roundtrip worst ${"%.2e".format(worstM)} m over 20k pts")

        // --- UTM inverse ---------------------------------------------------------------
        val proj = p.take(50_000).map { (la, lo) ->
            val u = Utm.forward(la, lo); Triple(u.eastingM, u.northingM, u.zone to (if (la >= 0) 'N' else 'S'))
        }
        val (inv, _) = timed(proj.size, 10_000) { i ->
            val (e, n, zh) = proj[i]; Utm.inverse(e, n, zh.first, zh.second)
        }
        row("utm_inverse", inv, proj.size, "")

        // --- Geodesic distance (Karney) -------------------------------------------------
        val pairs = p.zipWithNext().take(20_000)
        val (dist, _) = timed(pairs.size, 2_000) { i ->
            val (a, b) = pairs[i]; Geodesic.distanceM(a.first, a.second, b.first, b.second)
        }
        // Accuracy spot check: a known short baseline must be symmetric to sub-millimetre.
        val d1 = Geodesic.distanceM(41.347821, -76.022615, 41.348821, -76.021615)
        val d2 = Geodesic.distanceM(41.348821, -76.021615, 41.347821, -76.022615)
        row("geodesic_distance", dist, pairs.size, "symmetry |d1-d2|=${"%.2e".format(abs(d1 - d2))} m")

        // --- Geodesic bearing -----------------------------------------------------------
        val (brg, _) = timed(pairs.size, 2_000) { i ->
            val (a, b) = pairs[i]; Geodesic.initialBearingDeg(a.first, a.second, b.first, b.second)
        }
        row("geodesic_bearing", brg, pairs.size, "")

        // --- north/east delta --------------------------------------------------------------
        val (ned, _) = timed(pairs.size, 2_000) { i ->
            val (a, b) = pairs[i]; Geodesic.northEastDeltaM(a.first, a.second, b.first, b.second)
        }
        row("geodesic_north_east", ned, pairs.size, "")

        out.writeText(sb.toString())
        println("core benchmark written to ${out.absolutePath}")

        // Guard rails: a transform that drifts is not worth timing.
        check(worstM < 1e-3) { "UTM round-trip worst error ${worstM} m exceeds 1 mm" }
        check(abs(d1 - d2) < 1e-6) { "geodesic distance is not symmetric: $d1 vs $d2" }
    }
}
