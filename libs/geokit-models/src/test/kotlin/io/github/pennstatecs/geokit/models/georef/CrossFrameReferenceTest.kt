package io.github.pennstatecs.geokit.models.georef

import io.github.pennstatecs.geokit.models.glb.GlbContainer
import io.github.pennstatecs.geokit.models.mesh.MeshPoint
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import kotlin.math.acos
import kotlin.math.min

/**
 * prepareInFrame against PROJ (fixture georef/cross_frame_vectors.txt from tools/georef/gen_cross_frame_vectors.py):
 * every vertex through the time-dependent frame transformation at the declared epoch, ENU about the transformed
 * origin on the target ellipsoid. Tolerances: positions 1 mm (GeoKit's Helmert chain agrees with PROJ to ~1e-7 m;
 * float32 output ≤ 8 µm), target origin 1e-9° (≈ 0.1 mm), directions 2e-5 rad (finite-difference reference).
 * Frame transformation is not epoch propagation: source and target epoch are the same.
 */
class CrossFrameReferenceTest {
    private class Case(val name: String, val f: Map<String, List<String>>) {
        fun d(k: String) = f.getValue(k).map { it.toDouble() }.toDoubleArray()
        fun s(k: String) = f.getValue(k).single()
        override fun toString() = name
    }

    private val cases = run {
        val text = javaClass.getResourceAsStream("/georef/cross_frame_vectors.txt")!!.bufferedReader().readText()
        val out = ArrayList<Case>(); var name: String? = null; var f = LinkedHashMap<String, List<String>>()
        for (raw in text.lineSequence()) {
            val line = raw.trim(); if (line.isEmpty() || line.startsWith("#")) continue
            val p = line.split(' ')
            when (p[0]) { "case" -> { name = p[1]; f = LinkedHashMap() }; "end" -> out += Case(name!!, f); else -> f[p[0]] = p.drop(1) }
        }
        out
    }

    private fun glb(c: Case): ByteArray {
        val p = c.d("positions"); val n = c.d("normal"); val t = c.d("tangent")
        val bin = ByteBuffer.allocate(120).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0..2) { for (k in 0..2) bin.putFloat(p[3 * i + k].toFloat()); for (k in 0..2) bin.putFloat(n[k].toFloat()); for (k in 0..3) bin.putFloat(t[k].toFloat()) }
        val lo = (0..2).map { k -> (0..2).minOf { p[3 * it + k] } }; val hi = (0..2).map { k -> (0..2).maxOf { p[3 * it + k] } }
        val json = """{"asset":{"version":"2.0"},"nodes":[{"mesh":0}],"scenes":[{"nodes":[0]}],"scene":0,
            "meshes":[{"primitives":[{"attributes":{"POSITION":0,"NORMAL":1,"TANGENT":2}}]}],
            "accessors":[{"bufferView":0,"componentType":5126,"count":3,"type":"VEC3","min":[${lo.joinToString(",")}],"max":[${hi.joinToString(",")}]},
            {"bufferView":0,"byteOffset":12,"componentType":5126,"count":3,"type":"VEC3"},{"bufferView":0,"byteOffset":24,"componentType":5126,"count":3,"type":"VEC4"}],
            "bufferViews":[{"buffer":0,"byteLength":120,"byteStride":40}],"buffers":[{"byteLength":120}]}"""
        return GlbTestFixtures.glbWithJsonAndBin(json, bin.array())
    }

    private fun metadata(bytes: ByteArray, frame: String, lat: Double, lon: Double, h: Double, epoch: Double?): ModelGeoreferenceMetadata {
        val hash = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        return ModelGeoreferenceMetadata(ModelCoordinateReference(ModelCoordinateKind.GEOGRAPHIC, frame, epoch, 1.0, 1.0,
            ModelHeightReference.ELLIPSOIDAL, null, null, null, null), ModelEnuOrigin(lat, lon, h, frame, epoch),
            null, null, "LONGITUDE_LATITUDE_HEIGHT", "WEST_UP_NORTH", hash)
    }

    @Test fun `every vertex, normal and tangent matches PROJ in the target frame`() {
        check(cases.size == 24)
        var worstP = 0.0; var worstN = 0.0
        for (c in cases) {
            val bytes = glb(c); val saved = bytes.copyOf(); val o = c.d("origin")
            val out = ExplicitGlbPreparation.prepareInFrame(bytes, metadata(bytes, c.s("source"), o[0], o[1], o[2], 2026.0), null,
                c.s("target"), 2026.0, 10_000.0, 0.01)
            assertArrayEquals(saved, bytes)
            val glb = GlbContainer.parse(out)!!; val bin = glb.bin!!; val b = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN)
            fun v(off: Int) = MeshPoint(b.getFloat(bin.contentStart + off).toDouble(), b.getFloat(bin.contentStart + off + 4).toDouble(), b.getFloat(bin.contentStart + off + 8).toDouble())
            val ep = c.d("expected_positions"); val en = c.d("expected_normals"); val et = c.d("expected_tangents")
            for (i in 0..2) {
                val dp = (v(40 * i) - MeshPoint(ep[3 * i], ep[3 * i + 1], ep[3 * i + 2])).norm()
                val an = acos(min(1.0, v(40 * i + 12).unit().dot(MeshPoint(en[3 * i], en[3 * i + 1], en[3 * i + 2]))))
                val at = acos(min(1.0, v(40 * i + 24).unit().dot(MeshPoint(et[3 * i], et[3 * i + 1], et[3 * i + 2]))))
                worstP = maxOf(worstP, dp); worstN = maxOf(worstN, an, at)
                assertTrue("$c position $i Δ=$dp", dp <= 1e-3); assertTrue("$c normal $i $an", an <= 2e-5); assertTrue("$c tangent $i $at", at <= 2e-5)
            }
            val prov = JSONObject(glb.text(glb.json!!)).getJSONObject("asset").getJSONObject("extras").getJSONObject(ExplicitGlbPreparation.PREPARED_KEY)
            val to = prov.getJSONObject("targetOrigin"); val eo = c.d("target_origin")
            assertEquals("$c", 2, prov.getInt("version")); assertEquals(c.s("target"), to.getString("frameId")); assertEquals(2026.0, to.getDouble("epochYear"), 0.0)
            assertEquals("$c lat", eo[0], to.getDouble("latitudeDeg"), 1e-9); assertEquals("$c lon", eo[1], to.getDouble("longitudeDeg"), 1e-9)
            assertEquals("$c h", eo[2], to.getDouble("ellipsoidalHeightM"), 1e-4)
            assertEquals("VERIFIED_LEGACY", prov.getString("status"))
        }
        println("CrossFrameReferenceTest: ${cases.size} cases, worst position $worstP m, direction $worstN rad")
    }

    @Test fun `unavailable, beta, unknown-epoch and mismatched-epoch requests are rejected without touching the source`() {
        val c = cases.first(); val bytes = glb(c); val saved = bytes.copyOf(); val o = c.d("origin")
        fun rejects(meta: ModelGeoreferenceMetadata, target: String, epoch: Double) =
            assertThrows("$target @ $epoch", IllegalArgumentException::class.java) { ExplicitGlbPreparation.prepareInFrame(bytes, meta, null, target, epoch, 10_000.0, 0.01) }
        rejects(metadata(bytes, "itrf2014", o[0], o[1], o[2], 2026.0), "itrf2020", 2025.0)                 // epoch mismatch
        rejects(metadata(bytes, "itrf2014", o[0], o[1], o[2], null), "itrf2020", 2026.0)                   // unknown epoch
        rejects(metadata(bytes, "wgs84", o[0], o[1], o[2], 2026.0), "itrf2014", 2026.0)                    // no WGS84 ↔ ITRF equivalence
        rejects(metadata(bytes, "itrf2014", o[0], o[1], o[2], 2026.0), "natrf2022", 2026.0)               // beta, never default
        assertArrayEquals(saved, bytes)
    }
}
