package io.github.pennstatecs.geokit.models.analysis

import io.github.pennstatecs.geokit.geometry.RigidTransform3
import io.github.pennstatecs.geokit.geometry.Rotation3
import io.github.pennstatecs.geokit.geometry.Vector3
import io.github.pennstatecs.geokit.models.exchange.GeoJson
import io.github.pennstatecs.geokit.models.exchange.LandXml
import io.github.pennstatecs.geokit.models.mesh.MeshPoint
import io.github.pennstatecs.geokit.models.mesh.TriangleMesh
import io.github.pennstatecs.geokit.models.spatial.MeshSpatialIndex
import io.github.pennstatecs.geokit.tracking.DriftDiagnostics
import io.github.pennstatecs.geokit.tracking.TimedPose
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.random.Random

/**
 * Timings for the Iteration 2 capabilities on generated data. Skipped unless `GEOKIT_SYNTHETIC_BENCH` is set; not a CI
 * gate. Wall-clock on the machine that runs it (single run after warm-up where noted); compare only on one machine.
 * Results are cross-checked so that a fast wrong answer fails.
 */
class Iteration2Benchmark {
    /** Closed, manifold, outward-wound torus (major R, minor r) with nu × nv quads. */
    private fun torus(nu: Int, nv: Int, big: Double = 3.0, small: Double = 1.0): TriangleMesh {
        val v = DoubleArray(nu * nv * 3)
        for (i in 0 until nu) for (j in 0 until nv) {
            val u = 2 * Math.PI * i / nu; val w = 2 * Math.PI * j / nv; val k = (i * nv + j) * 3
            v[k] = (big + small * cos(w)) * cos(u); v[k + 1] = (big + small * cos(w)) * sin(u); v[k + 2] = small * sin(w)
        }
        val f = IntArray(nu * nv * 6); var t = 0
        for (i in 0 until nu) for (j in 0 until nv) {
            val a = i * nv + j; val b = ((i + 1) % nu) * nv + j; val c = ((i + 1) % nu) * nv + (j + 1) % nv; val d = i * nv + (j + 1) % nv
            f[t++] = a; f[t++] = b; f[t++] = c; f[t++] = a; f[t++] = c; f[t++] = d
        }
        return TriangleMesh(v, f)
    }

    private fun terrain(cells: Int, dz: Double = 0.0): TriangleMesh {
        val n = cells + 1; val v = DoubleArray(n * n * 3)
        for (j in 0 until n) for (i in 0 until n) { val k = (j * n + i) * 3; v[k] = i * 0.5; v[k + 1] = j * 0.5; v[k + 2] = 2 * sin(i * 0.05) * sin(j * 0.07) + dz }
        val f = IntArray(cells * cells * 6); var t = 0
        for (j in 0 until cells) for (i in 0 until cells) { val a = j * n + i; val b = a + 1; val c = a + n; val d = c + 1; f[t++] = a; f[t++] = b; f[t++] = d; f[t++] = a; f[t++] = d; f[t++] = c }
        return TriangleMesh(v, f)
    }

    private inline fun ms(block: () -> Unit): Double { val t = System.nanoTime(); block(); return (System.nanoTime() - t) / 1e6 }

    @Test fun iteration2Timings() {
        assumeTrue("set GEOKIT_SYNTHETIC_BENCH", System.getenv("GEOKIT_SYNTHETIC_BENCH") != null)
        println("BENCH2 jvm=${System.getProperty("java.version")} cpus=${Runtime.getRuntime().availableProcessors()} maxHeapMB=${Runtime.getRuntime().maxMemory() / 1048576}")

        for ((nu, nv) in listOf(224 to 224, 708 to 708)) {
            val mesh = torus(nu, nv)
            MeshTopologyAnalysis.analyze(mesh)
            var report: MeshTopologyReport? = null
            val topo = ms { report = MeshTopologyAnalysis.analyze(mesh) }
            assertTrue(report!!.supportsInsideOutside)
            // Torus volume 2π²Rr²; inscribed facets lose volume, a relative deficit of about (Δu² + Δv²)/6 (Δ = 2π/n).
            val exact = 2 * Math.PI * Math.PI * 3.0
            val deficit = (exact - report!!.signedVolume!!) / exact
            val du = 2 * Math.PI / nu; val dv = 2 * Math.PI / nv
            assertTrue("deficit $deficit", deficit > 0 && deficit < 1.2 * (du * du + dv * dv) / 6)
            val index = MeshSpatialIndex(mesh, 8)
            var sdOrNull: PseudoNormalSignedDistance? = null
            val build = ms { sdOrNull = PseudoNormalSignedDistance(index) }
            val sd = sdOrNull!!
            val r = Random(nu)
            val pts = List(20_000) { MeshPoint(r.nextDouble(-4.5, 4.5), r.nextDouble(-4.5, 4.5), r.nextDouble(-1.5, 1.5)) }
            pts.take(2000).forEach { sd.distance(it, 10.0) }
            var wrong = 0
            val q = ms {
                for (p in pts) {
                    val d = sd.distance(p, 10.0)!!
                    val tube = hypot(hypot(p.x, p.y) - 3.0, p.z) - 1.0   // analytic signed distance to the smooth torus
                    // Facet error is below 2e-4 at these resolutions; skip points within 1e-3 of the surface.
                    if (kotlin.math.abs(tube) > 1e-3 && (tube < 0) != (d.signedDistance!! < 0)) wrong++
                }
            }
            assertEquals(0, wrong)
            val nq = ms { for (p in pts) index.nearestPoint(p, 10.0) }
            val nearSurface = pts.map { MeshPoint(it.x * 0.0 + 4.0 * cos(it.x), 4.0 * sin(it.x), it.z * 0.05) }
            nearSurface.take(1000).forEach { index.nearestPoint(it, 10.0) }
            val nq2 = ms { for (p in nearSurface) index.nearestPoint(p, 10.0) }
            println("BENCH2 torus nearest_only_us=${"%.2f".format(nq * 1000 / pts.size)} nearest_near_surface_us=${"%.2f".format(nq2 * 1000 / pts.size)}")
            println("BENCH2 torus triangles=${mesh.triangleCount} topology_ms=${"%.0f".format(topo)} pseudonormal_build_ms=${"%.0f".format(build)} signed_query_us=${"%.2f".format(q * 1000 / pts.size)}")
        }

        val a = terrain(224); val b = terrain(224, 0.01)
        val ia = MeshSpatialIndex(a, 8); val ib = MeshSpatialIndex(b, 8)
        MeshComparison.compare(ia, ib, MeshComparisonOptions(2_000, maxDistanceM = 1.0, toleranceM = 0.02))
        var cmp: MeshComparisonResult? = null
        val c = ms { cmp = MeshComparison.compare(ia, ib, MeshComparisonOptions(100_000, maxDistanceM = 1.0, toleranceM = 0.02)) }
        // A 1 cm vertical offset is 1 cm × cos(slope) perpendicular: at most 1 cm, reached where the terrain is level.
        assertTrue(cmp!!.approximateHausdorffM!! <= 0.01 + 1e-12 && cmp!!.approximateHausdorffM!! > 0.0099)
        println("BENCH2 mesh_compare triangles=${a.triangleCount}x2 samples_per_direction=100000 ms=${"%.0f".format(c)}")

        val rr = Random(5)
        val poses = List(100_000) { i -> TimedPose(i * 0.05, RigidTransform3(Rotation3.fromAxisAngle(Vector3.Z, 1e-5 * i), Vector3(1e-4 * i * 0.05 + rr.nextDouble(-1e-3, 1e-3), 0.0, 0.0))) }
        DriftDiagnostics.analyze(poses.take(5000))
        val drift = ms { DriftDiagnostics.analyze(poses) }
        println("BENCH2 drift poses=${poses.size} window_s=10 ms=${"%.0f".format(drift)}")

        val xml = buildString {
            append("<LandXML><Units><Metric linearUnit=\"meter\"/></Units><CgPoints>")
            for (i in 0 until 100_000) append("<CgPoint name=\"P$i\">${4_500_000 + i * 0.001} ${500_000 + i * 0.002} ${300 + i % 7}</CgPoint>")
            append("</CgPoints></LandXML>")
        }
        LandXml.read(xml)
        var nPts = 0
        val lx = ms { nPts = LandXml.read(xml).points.size }
        assertEquals(100_000, nPts)
        val json = buildString {
            append("{\"type\":\"FeatureCollection\",\"features\":[")
            for (i in 0 until 100_000) { if (i > 0) append(','); append("{\"type\":\"Feature\",\"id\":$i,\"geometry\":{\"type\":\"Point\",\"coordinates\":[${-77 + i * 1e-6},${40 + i * 1e-6},${300 + i % 7}]},\"properties\":null}") }
            append("]}")
        }
        GeoJson.read(json)
        var nF = 0
        val gj = ms { nF = GeoJson.read(json).features.size }
        assertEquals(100_000, nF)
        println("BENCH2 landxml_cgpoints=100000 chars=${xml.length} ms=${"%.0f".format(lx)}; geojson_points=100000 chars=${json.length} ms=${"%.0f".format(gj)}")
    }
}
