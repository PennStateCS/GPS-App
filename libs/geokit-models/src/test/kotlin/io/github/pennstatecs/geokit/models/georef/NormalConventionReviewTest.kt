package io.github.pennstatecs.geokit.models.georef

import io.github.pennstatecs.geokit.models.glb.GlbContainer
import io.github.pennstatecs.geokit.models.mesh.MeshPoint
import io.github.pennstatecs.geokit.projection.Utm
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import kotlin.math.PI
import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * Review of the normal-convention heuristic (legacy degrees + metres; explicit US survey feet + metres).
 *
 * For a surface sloped θ: correct coordinate-space normals reproduce the geometry exactly (flat shading); metric-space
 * normals interpreted as coordinate covectors come out almost vertical, i.e. θ away from the geometry. The previous
 * rule (coordinate interpretation within 45° of the geometry) therefore ACCEPTED metric normals on every surface
 * sloped < 45° and wrote normals wrong by the slope angle.
 */
class NormalConventionReviewTest {
    private val lon0 = -75.3; private val lat0 = 41.2; private val h0 = 300.0
    private val kLon = 111_320.0 * cos(lat0 * PI / 180); private val kLat = 111_000.0

    /** Metric ENU point (east, north, up) -> legacy source (lon°, h, −lat°). */
    private fun legacy(e: Double, n: Double, u: Double) = doubleArrayOf(lon0 + e / kLon, h0 + u, -(lat0 + n / kLat))

    /** Output normal (west, up, north) -> stored legacy normal under each convention. */
    private fun coordinateStored(out: MeshPoint) = MeshPoint(-kLon * out.x, out.y, -kLat * out.z).unit()   // Jᵀ n
    private fun metricStored(out: MeshPoint) = MeshPoint(-out.x, out.y, -out.z).unit()                     // per-axis unit directions

    private class Prim(val mode: Int, val indices: IntArray?)

    private fun glb(pos: List<DoubleArray>, normals: List<MeshPoint>, prims: List<Prim>): ByteArray {
        val idx = prims.flatMap { (it.indices ?: IntArray(0)).toList() }
        val bin = ByteBuffer.allocate(pos.size * 24 + ((idx.size * 2 + 3) / 4) * 4).order(ByteOrder.LITTLE_ENDIAN)
        for (i in pos.indices) { for (k in 0..2) bin.putFloat(pos[i][k].toFloat()); bin.putFloat(normals[i].x.toFloat()).putFloat(normals[i].y.toFloat()).putFloat(normals[i].z.toFloat()) }
        val idxStart = pos.size * 24
        for (v in idx) bin.putShort(v.toShort())
        val lo = (0..2).map { k -> pos.minOf { it[k].toFloat().toDouble() } }; val hi = (0..2).map { k -> pos.maxOf { it[k].toFloat().toDouble() } }
        var off = 0
        val accessors = StringBuilder("""{"bufferView":0,"componentType":5126,"count":${pos.size},"type":"VEC3","min":[${lo.joinToString(",")}],"max":[${hi.joinToString(",")}]},
            {"bufferView":0,"byteOffset":12,"componentType":5126,"count":${pos.size},"type":"VEC3"}""")
        val primJson = prims.mapIndexed { pi, p ->
            if (p.indices == null) """{"attributes":{"POSITION":0,"NORMAL":1},"mode":${p.mode}}""" else {
                accessors.append(""",{"bufferView":1,"byteOffset":${off * 2},"componentType":5123,"count":${p.indices.size},"type":"SCALAR"}""")
                off += p.indices.size
                """{"attributes":{"POSITION":0,"NORMAL":1},"indices":${pi + 2 - prims.take(pi).count { it.indices == null }},"mode":${p.mode}}"""
            }
        }
        val json = """{"asset":{"version":"2.0"},"nodes":[{"mesh":0}],"scenes":[{"nodes":[0]}],"scene":0,
            "meshes":[{"primitives":[${primJson.joinToString(",")}]}],"accessors":[$accessors],
            "bufferViews":[{"buffer":0,"byteLength":${pos.size * 24},"byteStride":24},{"buffer":0,"byteOffset":$idxStart,"byteLength":${maxOf(2, idx.size * 2)}}],
            "buffers":[{"byteLength":${bin.capacity()}}]}"""
        return GlbTestFixtures.glbWithJsonAndBin(json, bin.array())
    }

    /** A 3×3 grid, 100 m on a side, rising east at [slopeDeg]; 8 triangles. */
    private fun slope(slopeDeg: Double, stored: (MeshPoint) -> MeshPoint, extra: Int = 0): Pair<ByteArray, MeshPoint> {
        val t = tan(slopeDeg * PI / 180)
        val pos = ArrayList<DoubleArray>()
        for (j in 0..2) for (i in 0..2) pos += legacy(50.0 * i, 50.0 * j, t * 50.0 * i)
        val out = MeshPoint(sin(slopeDeg * PI / 180), cos(slopeDeg * PI / 180), 0.0)   // west, up, north
        val normals = MutableList(9) { stored(out) }
        repeat(extra) { pos += legacy(10.0 + it, 10.0, 0.0); normals += MeshPoint(-1.0, 1.0, 1.0).unit() }   // unreferenced, arbitrary
        val tris = ArrayList<Int>()
        for (j in 0..1) for (i in 0..1) { val a = 3 * j + i; tris += listOf(a, a + 1, a + 3, a + 1, a + 4, a + 3) }
        return glb(pos, normals, listOf(Prim(4, tris.toIntArray()))) to out
    }

    private fun outputNormals(bytes: ByteArray, count: Int): List<MeshPoint> {
        val c = GlbContainer.parse(bytes)!!; val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN); val s = c.bin!!.contentStart
        return (0 until count).map { i -> MeshPoint(b.getFloat(s + 24 * i + 12).toDouble(), b.getFloat(s + 24 * i + 16).toDouble(), b.getFloat(s + 24 * i + 20).toDouble()) }
    }

    private fun angleDeg(a: MeshPoint, b: MeshPoint) = acos(min(1.0, a.unit().dot(b.unit()))) * 180 / PI
    private fun reproject(b: ByteArray) = GlbGeoreferenceReprojector.reproject(b)
    private fun rejectedDirection(r: GlbGeoreferenceReprojector.Result) =
        r is GlbGeoreferenceReprojector.Result.Rejected && r.reason == GlbGeoreferenceReprojector.Result.Rejected.Reason.INVALID_DIRECTION

    /** Regression (2026-11-29): metric normals on 2°–44° slopes were accepted (error = slope angle). */
    @Test fun `metric-space normals are rejected on gentle and moderate slopes`() {
        for (deg in listOf(2.0, 5.0, 10.0, 20.0, 30.0, 44.0, 60.0)) {
            val r = reproject(slope(deg, ::metricStored).first)
            assertTrue("$deg° metric normals: $r", rejectedDirection(r))
        }
    }

    @Test fun `coordinate-space normals are accepted and reproduce the geometry`() {
        for (deg in listOf(0.0, 2.0, 5.0, 20.0, 44.0, 60.0, 80.0)) {
            val (bytes, expected) = slope(deg, ::coordinateStored)
            val r = reproject(bytes) as GlbGeoreferenceReprojector.Result.Reprojected
            for (n in outputNormals(r.bytes, 9)) assertTrue("$deg°: ${angleDeg(n, expected)}°", angleDeg(n, expected) < 0.05)
        }
    }

    /** Regression (2026-11-29): unreferenced vertices counted as disagreeing and rejected valid models. */
    @Test fun `vertices no triangle references do not decide the convention`() {
        val r = reproject(slope(20.0, ::coordinateStored, extra = 3).first)
        assertTrue("$r", r is GlbGeoreferenceReprojector.Result.Reprojected)
    }

    @Test fun `smooth-shaded curved surfaces with coordinate normals are accepted at every tessellation`() {
        for ((rings, segments) in listOf(4 to 8, 6 to 12, 12 to 24, 24 to 48)) {
            val pos = ArrayList<DoubleArray>(); val normals = ArrayList<MeshPoint>(); val R = 100.0
            for (k in 0..rings) for (s in 0 until segments) {
                val th = (PI / 2) * k / rings; val ph = 2 * PI * s / segments
                val e = R * sin(th) * cos(ph); val n = R * sin(th) * sin(ph); val u = R * cos(th)
                pos += legacy(e, n, u); normals += coordinateStored(MeshPoint(-e, u, n).unit())
            }
            val tris = ArrayList<Int>()
            for (k in 0 until rings) for (s in 0 until segments) {
                val a = k * segments + s; val b = k * segments + (s + 1) % segments; val c = a + segments; val d = b + segments
                tris += listOf(a, c, b, b, c, d)
            }
            val r = reproject(glb(pos, normals, listOf(Prim(4, tris.toIntArray()))))
            assertTrue("dome $rings×$segments: $r", r is GlbGeoreferenceReprojector.Result.Reprojected)
        }
    }

    @Test fun `strips and fans decide like triangle lists`() {
        val t = tan(20 * PI / 180)
        val pos = listOf(legacy(0.0, 0.0, 0.0), legacy(100.0, 0.0, 100 * t), legacy(0.0, 100.0, 0.0), legacy(100.0, 100.0, 100 * t))
        val out = MeshPoint(sin(20 * PI / 180), cos(20 * PI / 180), 0.0)
        for (mode in listOf(5, 6)) {
            val order = if (mode == 5) intArrayOf(0, 1, 2, 3) else intArrayOf(0, 1, 3, 2)
            assertTrue("mode $mode coordinate", reproject(glb(pos, List(4) { coordinateStored(out) }, listOf(Prim(mode, order)))) is GlbGeoreferenceReprojector.Result.Reprojected)
            assertTrue("mode $mode metric", rejectedDirection(reproject(glb(pos, List(4) { metricStored(out) }, listOf(Prim(mode, order))))))
        }
    }

    @Test fun `points, lines and inconsistent normals fail closed, degenerate-only triangles do not vote`() {
        val (bytes, out) = slope(20.0, ::coordinateStored)
        val pos = (0..2).map { legacy(50.0 * it, 0.0, 0.0) }
        val oblique = List(3) { coordinateStored(out) }
        assertTrue("points", rejectedDirection(reproject(glb(pos, oblique, listOf(Prim(0, null))))))
        assertTrue("lines", rejectedDirection(reproject(glb(pos, oblique, listOf(Prim(1, intArrayOf(0, 1, 1, 2)))))))
        // Degenerate-only triangles render nothing, so their normals are never displayed and do not vote.
        assertTrue("degenerate only", reproject(glb(pos, oblique, listOf(Prim(4, intArrayOf(0, 0, 1, 1, 2, 2))))) is GlbGeoreferenceReprojector.Result.Reprojected)
        // 80° from the geometry under the coordinate convention and further under the metric one.
        val g = slope(20.0, { coordinateStored(MeshPoint(-sin(PI / 3), cos(PI / 3), 0.0)) }).first
        assertTrue("inconsistent", rejectedDirection(reproject(g)))
        assertTrue(reproject(bytes) is GlbGeoreferenceReprojector.Result.Reprojected)
    }

    @Test fun `explicit UTM in US survey feet with metric normals on a moderate slope is rejected`() {
        val ft = 1200.0 / 3937.0; val utm = Utm.projection(18, 'N')
        val (e0, n0) = utm.forward(lat0, lon0); val t = tan(20 * PI / 180)
        val pos = ArrayList<DoubleArray>()
        for (j in 0..2) for (i in 0..2) pos += doubleArrayOf((e0 + 50.0 * i) / ft, (n0 + 50.0 * j) / ft, h0 + t * 50.0 * i)
        // Source axes EAST_NORTH_HEIGHT; output WEST_UP_NORTH. Surface normal in ENU: (−sin, 0, cos).
        val enu = MeshPoint(-sin(20 * PI / 180), 0.0, cos(20 * PI / 180))
        fun run(stored: MeshPoint): Boolean {
            val tris = ArrayList<Int>(); for (j in 0..1) for (i in 0..1) { val a = 3 * j + i; tris += listOf(a, a + 1, a + 3, a + 1, a + 4, a + 3) }
            val bytes = glb(pos, List(9) { stored }, listOf(Prim(4, tris.toIntArray())))
            val hash = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
            val meta = ModelGeoreferenceMetadata(ModelCoordinateReference(ModelCoordinateKind.UTM, "wgs84", 2026.0, ft, 1.0,
                ModelHeightReference.ELLIPSOIDAL, null, 18, 'N', null), ModelEnuOrigin(lat0, lon0, h0, "wgs84", 2026.0), null, null,
                "EAST_NORTH_HEIGHT", "WEST_UP_NORTH", hash)
            return try { ExplicitGlbPreparation.prepare(bytes, meta, null, 2000.0, 0.01); true } catch (e: IllegalArgumentException) { false }
        }
        // Metric convention: components are metres along each axis. Coordinate convention: covector in (ft, ft, m) = Jᵀ n.
        assertEquals("metric rejected", false, run(enu))
        assertEquals("coordinate accepted", true, run(MeshPoint(enu.x * ft, enu.y * ft, enu.z).unit()))
    }

    @Suppress("unused") private fun norm(v: DoubleArray) = sqrt(v.sumOf { it * it })
}
