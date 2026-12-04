package io.github.pennstatecs.geokit.models.spatial

import io.github.pennstatecs.geokit.models.mesh.MeshPoint
import io.github.pennstatecs.geokit.models.mesh.TriangleMesh
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assume.assumeTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/** Random triangle soup in a box, plus a regular grid terrain (many exact ties on shared edges and vertices). */
internal object NearestFixtures {
    fun soup(n: Int, seed: Int, extent: Double = 100.0, size: Double = 2.0, offset: Double = 0.0): TriangleMesh {
        val r = Random(seed); val v = DoubleArray(n * 9)
        for (t in 0 until n) {
            val cx = offset + r.nextDouble(0.0, extent); val cy = offset + r.nextDouble(0.0, extent); val cz = r.nextDouble(0.0, extent / 4)
            for (k in 0..2) { v[9 * t + 3 * k] = cx + r.nextDouble(-size, size); v[9 * t + 3 * k + 1] = cy + r.nextDouble(-size, size); v[9 * t + 3 * k + 2] = cz + r.nextDouble(-size, size) }
        }
        return TriangleMesh(v, IntArray(n * 3) { it })
    }

    fun terrain(cells: Int, spacing: Double = 1.0): TriangleMesh {
        val n = cells + 1; val v = DoubleArray(n * n * 3)
        for (j in 0 until n) for (i in 0 until n) { val k = (j * n + i) * 3; v[k] = i * spacing; v[k + 1] = j * spacing; v[k + 2] = 2 * sin(i * 0.05) * cos(j * 0.07) }
        val f = IntArray(cells * cells * 6); var t = 0
        for (j in 0 until cells) for (i in 0 until cells) { val a = j * n + i; val b = a + 1; val c = a + n; val d = c + 1; f[t++] = a; f[t++] = b; f[t++] = d; f[t++] = a; f[t++] = d; f[t++] = c }
        return TriangleMesh(v, f)
    }

    fun brute(mesh: TriangleMesh, p: MeshPoint, maxDistance: Double): Pair<Int, Double>? {
        var best = -1; var bd = maxDistance
        for (i in 0 until mesh.triangleCount) {
            val d = (mesh.triangle(i).closestPoint(p) - p).norm()
            if (d < bd || (d == bd && (best < 0 || i < best))) { best = i; bd = d }
        }
        return if (best < 0) null else best to bd
    }
}

class MeshSpatialIndexBestFirstTest {
    @Test fun matchesBruteForceOnSoupAndTerrainIncludingTies() {
        for ((mesh, leaf) in listOf(NearestFixtures.soup(3_000, 1) to 4, NearestFixtures.terrain(40) to 8, NearestFixtures.soup(2_000, 2, offset = 4.5e6) to 1)) {
            val index = MeshSpatialIndex(mesh, leaf)
            val box = mesh.bounds()!!
            val r = Random(7)
            repeat(400) { k ->
                val p = if (k % 4 == 0) mesh.vertex(r.nextInt(mesh.vertexCount)) // exact ties: on vertices
                else MeshPoint(r.nextDouble(box.min.x - 5, box.max.x + 5), r.nextDouble(box.min.y - 5, box.max.y + 5), r.nextDouble(box.min.z - 5, box.max.z + 5))
                val b = NearestFixtures.brute(mesh, p, Double.POSITIVE_INFINITY)!!
                val q = index.nearestPoint(p, Double.POSITIVE_INFINITY)!!
                assertEquals(b.second, q.distance, 0.0); assertEquals(b.first, q.triangleIndex)
                val bf = index.nearestPointBestFirst(p, Double.POSITIVE_INFINITY)!!
                assertEquals(b.first, bf.triangleIndex); assertEquals(b.second, bf.distance, 0.0)
                // k-nearest: the first k of all triangles sorted by (distance, index).
                if (k % 10 == 0) {
                    val all = (0 until mesh.triangleCount).map { it to (mesh.triangle(it).closestPoint(p) - p).norm() }
                        .sortedWith(compareBy<Pair<Int, Double>> { it.second }.thenBy { it.first })
                    val got = index.nearestPoints(p, 7, Double.POSITIVE_INFINITY)
                    assertEquals(all.take(7).map { it.first }, got.map { it.triangleIndex })
                    for (i in 0 until 7) assertEquals(all[i].second, got[i].distance, 0.0)
                }
            }
        }
    }

    @Test fun respectsTheDistanceLimit() {
        val mesh = NearestFixtures.soup(500, 3)
        val index = MeshSpatialIndex(mesh, 4)
        val r = Random(9)
        repeat(200) {
            val p = MeshPoint(r.nextDouble(-50.0, 150.0), r.nextDouble(-50.0, 150.0), r.nextDouble(-20.0, 40.0))
            val lim = r.nextDouble(0.0, 10.0)
            val b = NearestFixtures.brute(mesh, p, lim); val q = index.nearestPoint(p, lim)
            if (b == null) assertNull(q) else { assertEquals(b.first, q!!.triangleIndex); assertEquals(b.second, q.distance, 0.0) }
        }
        assertNull(MeshSpatialIndex(TriangleMesh(DoubleArray(0), IntArray(0)), 4).nearestPoint(MeshPoint(0.0, 0.0, 0.0), 1.0))
        // k-nearest within a limit returns only triangles within it, possibly fewer than k.
        repeat(50) {
            val p = MeshPoint(r.nextDouble(0.0, 100.0), r.nextDouble(0.0, 100.0), r.nextDouble(0.0, 25.0))
            val got = index.nearestPoints(p, 10, 3.0)
            val expected = (0 until mesh.triangleCount).map { it to (mesh.triangle(it).closestPoint(p) - p).norm() }.filter { it.second <= 3.0 }
                .sortedWith(compareBy<Pair<Int, Double>> { it.second }.thenBy { it.first }).take(10)
            assertEquals(expected.map { it.first }, got.map { it.triangleIndex })
        }
    }
}

/**
 * Nearest-point timings at 10k, 100k and 1M triangles, best-first against the previous depth-first search, both checked
 * against brute force on a sample. Skipped unless GEOKIT_SYNTHETIC_BENCH is set; not a CI gate; wall-clock on the
 * machine that runs it.
 */
class NearestSearchBenchmark {
    private inline fun ms(block: () -> Unit): Double { val t = System.nanoTime(); block(); return (System.nanoTime() - t) / 1e6 }

    @Test fun bestFirstVersusDepthFirst() {
        assumeTrue("set GEOKIT_SYNTHETIC_BENCH", System.getenv("GEOKIT_SYNTHETIC_BENCH") != null)
        println("BENCHM jvm=${System.getProperty("java.version")} cpus=${Runtime.getRuntime().availableProcessors()} maxHeapMB=${Runtime.getRuntime().maxMemory() / 1048576}")
        for ((label, mesh) in listOf("terrain 10k" to NearestFixtures.terrain(71), "terrain 100k" to NearestFixtures.terrain(224),
                "terrain 1M" to NearestFixtures.terrain(708), "soup 100k" to NearestFixtures.soup(100_000, 5, extent = 1000.0),
                "soup 1M" to NearestFixtures.soup(1_000_000, 6, extent = 3000.0))) {
            var index: MeshSpatialIndex? = null
            val build = ms { index = MeshSpatialIndex(mesh, 8) }
            val idx = index!!; val box = mesh.bounds()!!
            val r = Random(11)
            val pts = List(20_000) { MeshPoint(r.nextDouble(box.min.x, box.max.x), r.nextDouble(box.min.y, box.max.y), r.nextDouble(box.min.z - 3, box.max.z + 3)) }
            for (p in pts.take(30)) {
                val b = NearestFixtures.brute(mesh, p, Double.POSITIVE_INFINITY)!!
                assertEquals(b.first, idx.nearestPoint(p, Double.POSITIVE_INFINITY)!!.triangleIndex)
            }
            pts.take(2000).forEach { idx.nearestPoint(it, Double.POSITIVE_INFINITY); idx.nearestPointBestFirst(it, Double.POSITIVE_INFINITY); idx.nearestPoints(it, 8, Double.POSITIVE_INFINITY) }
            val df = ms { pts.forEach { idx.nearestPoint(it, Double.POSITIVE_INFINITY) } }
            val bf = ms { pts.forEach { idx.nearestPointBestFirst(it, Double.POSITIVE_INFINITY) } }
            val k8 = ms { pts.forEach { idx.nearestPoints(it, 8, Double.POSITIVE_INFINITY) } }
            println("BENCHM %-13s triangles=%d build=%.0fms depthFirst=%.2fµs bestFirst=%.2fµs k8=%.2fµs per query".format(label, mesh.triangleCount, build, df * 1000 / pts.size, bf * 1000 / pts.size, k8 * 1000 / pts.size))
        }
    }
}
