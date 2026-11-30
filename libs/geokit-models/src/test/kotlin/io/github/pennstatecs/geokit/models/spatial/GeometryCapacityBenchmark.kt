package io.github.pennstatecs.geokit.models.spatial

import io.github.pennstatecs.geokit.models.gltf.GlbMeshReader
import io.github.pennstatecs.geokit.models.mesh.MeshPoint
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Second-stage geometry benchmark: the query types the registration workflow actually uses, and
 * behaviour under concurrent index construction.
 *
 * Skipped unless `BENCH_MODELS_DIR` is set. Writes to `BENCH_CAP_OUT`.
 *
 * `firstHit` was covered in GeometryBenchmark. Surveying correspondence capture also leans on
 * `nearestPoint` (surface snapping), which traverses differently and is worth measuring on its own
 * rather than assumed to behave like ray casting.
 */
class GeometryCapacityBenchmark {

    private fun pct(sorted: LongArray, p: Double) = sorted[((sorted.size - 1) * p).toInt()] / 1000.0

    @Test
    fun nearestPointAndConcurrency() {
        val dir = System.getenv("BENCH_MODELS_DIR")
        assumeTrue("set BENCH_MODELS_DIR", dir != null)
        val out = File(System.getenv("BENCH_CAP_OUT") ?: "geometry-capacity.csv")
        out.parentFile?.mkdirs()
        val models = File(dir!!).listFiles { f: File -> f.name.endsWith(".glb") }
            ?.sortedBy { it.length() } ?: emptyList()
        assumeTrue("no models", models.isNotEmpty())

        val sb = StringBuilder("model,triangles,nearest_median_us,nearest_p95_us,nearest_p99_us,"
            + "nearest_hits,build_serial_ms,build_4x_parallel_ms,parallel_speedup\n")

        for (f in models) {
            val mesh = try { GlbMeshReader.read(f.readBytes(), 4_000_000, 6_000_000) }
                       catch (e: Exception) { continue }
            if (mesh.triangleCount < 100) continue
            val index = MeshSpatialIndex(mesh, 16)

            // Bounds for deterministic probe points.
            var lo = Triple(Double.MAX_VALUE, Double.MAX_VALUE, Double.MAX_VALUE)
            var hi = Triple(-Double.MAX_VALUE, -Double.MAX_VALUE, -Double.MAX_VALUE)
            for (i in 0 until mesh.vertexCount) {
                val v = mesh.vertex(i)
                lo = Triple(minOf(lo.first, v.x), minOf(lo.second, v.y), minOf(lo.third, v.z))
                hi = Triple(maxOf(hi.first, v.x), maxOf(hi.second, v.y), maxOf(hi.third, v.z))
            }
            var s = 24680L
            fun r(): Double { s = s * 6364136223846793005L + 1442695040888963407L
                              return ((s ushr 11).toDouble() / (1L shl 53).toDouble()) }
            val n = if (mesh.triangleCount > 250_000) 2_000 else 10_000
            val probes = (0 until n).map {
                MeshPoint(lo.first + r() * (hi.first - lo.first),
                          lo.second + r() * (hi.second - lo.second) + 0.5,
                          lo.third + r() * (hi.third - lo.third))
            }
            val reach = maxOf(hi.first - lo.first, hi.third - lo.third).coerceAtLeast(1.0)
            repeat(minOf(300, probes.size)) { index.nearestPoint(probes[it], reach) }
            val times = LongArray(probes.size); var hits = 0
            for ((i, p) in probes.withIndex()) {
                val t0 = System.nanoTime()
                val np = index.nearestPoint(p, reach)
                times[i] = System.nanoTime() - t0
                if (np != null) hits++
            }
            times.sort()

            // Serial vs 4-way parallel construction of independent indexes over the same mesh.
            // The app builds one index at a time under a semaphore; this measures whether the
            // construction path has any shared state that would serialise or corrupt it.
            val t0 = System.nanoTime()
            repeat(4) { MeshSpatialIndex(mesh, 16) }
            val serialMs = (System.nanoTime() - t0) / 1e6
            val pool = Executors.newFixedThreadPool(4)
            val t1 = System.nanoTime()
            val futures = (0 until 4).map { pool.submit<Int> { MeshSpatialIndex(mesh, 16).hashCode() } }
            futures.forEach { it.get(120, TimeUnit.SECONDS) }
            val parMs = (System.nanoTime() - t1) / 1e6
            pool.shutdownNow()

            sb.append("${f.name},${mesh.triangleCount},${"%.1f".format(pct(times,0.50))},"
                + "${"%.1f".format(pct(times,0.95))},${"%.1f".format(pct(times,0.99))},$hits,"
                + "${"%.0f".format(serialMs)},${"%.0f".format(parMs)},"
                + "${"%.2f".format(serialMs / parMs)}\n")
            println("  ${f.name}: ${mesh.triangleCount} tris nearest median=${"%.1f".format(pct(times,0.50))}us "
                + "p99=${"%.1f".format(pct(times,0.99))}us hits=$hits/${probes.size} "
                + "build 4x serial=${"%.0f".format(serialMs)}ms parallel=${"%.0f".format(parMs)}ms")
        }
        out.writeText(sb.toString())
        println("capacity benchmark written to ${out.absolutePath}")
    }
}
