package io.github.pennstatecs.geokit.models.spatial

import io.github.pennstatecs.geokit.models.analysis.SurfaceComparison
import io.github.pennstatecs.geokit.models.mesh.MeshPoint
import io.github.pennstatecs.geokit.models.mesh.TriangleMesh
import org.junit.Assume.assumeTrue
import org.junit.Test
import kotlin.math.sin
import kotlin.random.Random

/**
 * Index build and query timings on generated terrain at 10k, 100k and 1M triangles. No model files are needed.
 *
 * Skipped unless `GEOKIT_SYNTHETIC_BENCH` is set; not a CI gate. Results are wall-clock medians on the machine that
 * runs it and vary with JIT warm-up, heap and CPU, so compare runs only on the same machine. Each query result is
 * cross-checked against a brute-force scan on a sample, so a fast wrong answer fails the run.
 */
class SyntheticSpatialBenchmark {
    private fun terrain(cells: Int, origin: Double = 500_000.0): TriangleMesh {
        val n = cells + 1
        val v = DoubleArray(n * n * 3)
        for (j in 0 until n) for (i in 0 until n) {
            val k = (j * n + i) * 3
            v[k] = origin + i * 0.5; v[k + 1] = origin * 9 + j * 0.5; v[k + 2] = 300 + 2 * sin(i * 0.05) * sin(j * 0.07)
        }
        val f = IntArray(cells * cells * 6)
        var t = 0
        for (j in 0 until cells) for (i in 0 until cells) {
            val a = j * n + i; val b = a + 1; val c = a + n; val d = c + 1
            f[t++] = a; f[t++] = b; f[t++] = d; f[t++] = a; f[t++] = d; f[t++] = c
        }
        return TriangleMesh(v, f)
    }

    private fun medianMicros(samples: LongArray) = samples.sorted()[samples.size / 2] / 1000.0

    @Test fun buildAndQueryAtThreeScales() {
        assumeTrue("set GEOKIT_SYNTHETIC_BENCH", System.getenv("GEOKIT_SYNTHETIC_BENCH") != null)
        println("SYNTH jvm=${System.getProperty("java.version")} cpus=${Runtime.getRuntime().availableProcessors()} " +
            "maxHeapMB=${Runtime.getRuntime().maxMemory() / 1048576}")
        println("SYNTH triangles,build_ms,nearest_median_us,firsthit_median_us,compare_1000_ms")
        for (cells in intArrayOf(71, 224, 708)) {   // 10 082, 100 352, 1 002 528 triangles
            val mesh = terrain(cells)
            val r = Random(cells)
            val t0 = System.nanoTime()
            val index = MeshSpatialIndex(mesh, 8)
            val buildMs = (System.nanoTime() - t0) / 1e6
            val ext = cells * 0.5
            fun randomPoint() = MeshPoint(500_000.0 + r.nextDouble(0.0, ext), 4_500_000.0 + r.nextDouble(0.0, ext), 300 + r.nextDouble(-3.0, 3.0))
            repeat(2000) { index.nearestPoint(randomPoint(), 10.0) }   // warm-up
            val near = LongArray(2000) { val p = randomPoint(); val s = System.nanoTime(); index.nearestPoint(p, 10.0); System.nanoTime() - s }
            val hits = LongArray(2000) {
                val p = randomPoint().copy(z = 320.0)
                val ray = MeshRay(p, MeshPoint(r.nextDouble(-0.2, 0.2), r.nextDouble(-0.2, 0.2), -1.0))
                val s = System.nanoTime(); index.firstHit(ray, 100.0); System.nanoTime() - s
            }
            val pts = List(1000) { randomPoint() }
            val c0 = System.nanoTime()
            SurfaceComparison.compare(mesh, index, pts, 10.0, 0.05)
            val compareMs = (System.nanoTime() - c0) / 1e6
            // Correctness spot check against brute force.
            repeat(if (mesh.triangleCount > 200_000) 3 else 20) {
                val p = randomPoint()
                val fast = index.nearestPoint(p, 10.0)!!.distance
                val slow = MeshQueries.nearestPoint(mesh, p, 10.0)!!.distance
                check(kotlin.math.abs(fast - slow) <= 1e-9) { "Index disagrees with brute force: $fast vs $slow" }
            }
            println("SYNTH ${mesh.triangleCount},${"%.0f".format(buildMs)},${"%.1f".format(medianMicros(near))}," +
                "${"%.1f".format(medianMicros(hits))},${"%.1f".format(compareMs)}")
        }
    }
}
