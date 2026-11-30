package io.github.pennstatecs.geokit.models.spatial

import io.github.pennstatecs.geokit.models.gltf.GlbMeshReader
import io.github.pennstatecs.geokit.models.mesh.MeshPoint
import io.github.pennstatecs.geokit.models.mesh.TriangleMesh
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * Geometry indexing and picking benchmark over real GLB files.
 *
 * Skipped unless `-Dbench.models.dir=<dir>` names a directory of `.glb` files, so an ordinary test
 * run (and CI) is unaffected. Results go to `-Dbench.out=<csv>`, default `geometry-bench.csv`.
 *
 * This is a benchmark, not a correctness test, with one exception: every model also has a subset of
 * its ray hits checked against a brute-force scan of all triangles, because a fast index that
 * returns the wrong triangle is worthless for survey picking. A mismatch fails the run.
 *
 *   gradlew -p libs :geokit-models:test --tests '*GeometryBenchmark*' \
 *     -Dbench.models.dir=... -Dbench.out=...
 */
class GeometryBenchmark {

    private fun gcQuiet() {
        repeat(3) { System.gc(); Thread.sleep(60) }
    }

    private fun usedBytes(): Long {
        val rt = Runtime.getRuntime()
        return rt.totalMemory() - rt.freeMemory()
    }

    /** Deterministic rays aimed through the mesh bounds, plus deliberate misses. */
    private fun rays(mesh: TriangleMesh, count: Int): List<MeshRay> {
        var lo = Triple(Double.MAX_VALUE, Double.MAX_VALUE, Double.MAX_VALUE)
        var hi = Triple(-Double.MAX_VALUE, -Double.MAX_VALUE, -Double.MAX_VALUE)
        for (i in 0 until mesh.vertexCount) {
            val v = mesh.vertex(i)
            lo = Triple(minOf(lo.first, v.x), minOf(lo.second, v.y), minOf(lo.third, v.z))
            hi = Triple(maxOf(hi.first, v.x), maxOf(hi.second, v.y), maxOf(hi.third, v.z))
        }
        val cx = (lo.first + hi.first) / 2; val cz = (lo.third + hi.third) / 2
        val sx = (hi.first - lo.first).coerceAtLeast(1e-9)
        val sz = (hi.third - lo.third).coerceAtLeast(1e-9)
        val top = hi.second + maxOf(sx, sz)
        var state = 987654321L
        fun rnd(): Double { state = (state * 6364136223846793005L + 1442695040888963407L); return ((state ushr 11).toDouble() / (1L shl 53).toDouble()) }
        return (0 until count).map { i ->
            if (i % 10 == 9) {   // deliberate miss: well outside the footprint, pointing away
                MeshRay(MeshPoint(cx + sx * 5, top, cz + sz * 5), MeshPoint(0.0, 1.0, 0.0))
            } else {
                val x = lo.first + rnd() * sx
                val z = lo.third + rnd() * sz
                MeshRay(MeshPoint(x, top, z), MeshPoint(0.0, -1.0, 0.0))
            }
        }
    }

    /** Brute-force nearest forward hit, used only to validate the index. */
    private fun bruteFirstHit(mesh: TriangleMesh, ray: MeshRay, maxDistance: Double): Double? {
        var best: Double? = null
        for (t in 0 until mesh.triangleCount) {
            val d = MeshQueries.intersectTriangle(ray, mesh.triangle(t), maxDistance)?.distance ?: continue
            if (best == null || d < best) best = d
        }
        return best
    }

    @Test
    fun benchmarkGeometryIndexing() {
        // Env first: Gradle test JVMs inherit the daemon environment, but not -D properties,
        // so an env var works without changing the (frozen) libs build files.
        val dir = System.getenv("BENCH_MODELS_DIR") ?: System.getProperty("bench.models.dir")
        assumeTrue("set BENCH_MODELS_DIR to run", dir != null)
        val models = File(dir!!).listFiles { f: File -> f.name.endsWith(".glb") }
            ?.sortedBy { it.length() } ?: emptyList()
        assumeTrue("no .glb files in $dir", models.isNotEmpty())

        val out = File(System.getenv("BENCH_GEOM_OUT") ?: System.getProperty("bench.out")
            ?: "geometry-bench.csv")
        out.printWriter().use { w ->
            w.println("model,file_bytes,read_ms,vertices,triangles,build_ms,index_retained_kb," +
                "build_peak_kb,q_count,q_median_us,q_p95_us,q_p99_us,q_max_us,hits,verify_checked,verify_ok")
            for (f in models) {
                val bytes = f.readBytes()
                val t0 = System.nanoTime()
                val mesh = try {
                    GlbMeshReader.read(bytes, 4_000_000, 6_000_000)
                } catch (e: Exception) {
                    w.println("${f.name},${f.length()},,,,READ_FAILED:${e.javaClass.simpleName},,,,,,,,,")
                    println("  ${f.name}: read failed ${e.javaClass.simpleName}: ${e.message}")
                    continue
                }
                val readMs = (System.nanoTime() - t0) / 1e6

                gcQuiet()
                val before = usedBytes()
                val t1 = System.nanoTime()
                val index = MeshSpatialIndex(mesh, 16)
                val buildMs = (System.nanoTime() - t1) / 1e6
                val afterBuild = usedBytes()
                gcQuiet()
                val retained = usedBytes() - before

                // Queries
                val qs = rays(mesh, if (mesh.triangleCount > 250_000) 2_000 else 10_000)
                repeat(minOf(500, qs.size)) { index.firstHit(qs[it], Double.POSITIVE_INFINITY) }  // warm up
                val times = LongArray(qs.size)
                var hits = 0
                for ((i, r) in qs.withIndex()) {
                    val s = System.nanoTime()
                    val h = index.firstHit(r, Double.POSITIVE_INFINITY)
                    times[i] = System.nanoTime() - s
                    if (h != null) hits++
                }
                times.sort()
                fun pct(p: Double) = times[((times.size - 1) * p).toInt()] / 1000.0

                // Correctness against brute force on a small subset (expensive on big meshes).
                var checked = 0; var ok = 0
                val step = maxOf(1, qs.size / 12)
                var i = 0
                while (i < qs.size && checked < 12) {
                    val expected = bruteFirstHit(mesh, qs[i], Double.POSITIVE_INFINITY)
                    val actual = index.firstHit(qs[i], Double.POSITIVE_INFINITY)?.hit?.distance
                    checked++
                    val agree = when {
                        expected == null && actual == null -> true
                        expected == null || actual == null -> false
                        else -> Math.abs(expected - actual) <= 1e-9 * maxOf(1.0, Math.abs(expected))
                    }
                    if (agree) ok++ else println("  ${f.name}: MISMATCH ray[$i] brute=$expected index=$actual")
                    i += step
                }

                w.println("${f.name},${f.length()},${"%.1f".format(readMs)},${mesh.vertexCount}," +
                    "${mesh.triangleCount},${"%.1f".format(buildMs)},${retained / 1024}," +
                    "${(afterBuild - before) / 1024},${qs.size},${"%.1f".format(pct(0.50))}," +
                    "${"%.1f".format(pct(0.95))},${"%.1f".format(pct(0.99))}," +
                    "${"%.1f".format(times.last() / 1000.0)},$hits,$checked,$ok")
                println("  ${f.name}: ${mesh.triangleCount} tris build=${"%.0f".format(buildMs)}ms " +
                    "retained=${retained / 1024}kB median=${"%.1f".format(pct(0.50))}us " +
                    "p99=${"%.1f".format(pct(0.99))}us verify=$ok/$checked")
                check(ok == checked) { "${f.name}: index disagreed with brute force ($ok/$checked)" }
            }
        }
        println("geometry benchmark written to ${out.absolutePath}")
    }
}
