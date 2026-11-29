package io.github.pennstatecs.geokit.models.georef

import io.github.pennstatecs.geokit.models.glb.GlbContainer
import io.github.pennstatecs.geokit.models.mesh.MeshPoint
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import kotlin.math.acos
import kotlin.math.min

/**
 * Positions, normals and tangents after legacy and explicit reprojection against independent PROJ references
 * (fixture georef/direction_vectors.txt from tools/georef/gen_direction_vectors.py). The reference never uses an
 * inverse transpose: expected normals are cross products of the PROJ-transformed differential surface directions.
 *
 * Tolerances: positions 1 mm (GeoKit projections agree with PROJ to < 1 µm; float32 output of ≤ 100 m local values
 * rounds by ≤ 8 µm). Directions 2e-5 rad (reference Jacobian by finite differences: step sensitivity ≤ 1.2e-6
 * relative; float32 output ≈ 6e-8).
 */
class DirectionReferenceTest {
    private class Case(val name: String, val f: Map<String, List<String>>) {
        fun d(k: String) = f.getValue(k).map { it.toDouble() }.toDoubleArray()
        fun s(k: String) = f[k]?.joinToString(" ")
        override fun toString() = name
    }

    private val cases: List<Case> = run {
        val text = javaClass.getResourceAsStream("/georef/direction_vectors.txt")!!.bufferedReader().readText()
        val out = ArrayList<Case>(); var name: String? = null; var f = LinkedHashMap<String, List<String>>()
        for (raw in text.lineSequence()) {
            val line = raw.trim(); if (line.isEmpty() || line.startsWith("#")) continue
            val p = line.split(' ')
            when (p[0]) { "case" -> { name = p[1]; f = LinkedHashMap() }; "end" -> out += Case(name!!, f); else -> f[p[0]] = p.drop(1) }
        }
        out
    }

    /** One non-indexed triangle with interleaved POSITION / NORMAL / TANGENT (stride 40). */
    private fun glb(c: Case): ByteArray {
        val p = c.d("positions"); val n = c.d("normal"); val t = c.d("tangent")
        val bin = ByteBuffer.allocate(3 * 40).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0..2) {
            for (k in 0..2) bin.putFloat(p[3 * i + k].toFloat())
            for (k in 0..2) bin.putFloat(n[k].toFloat())
            for (k in 0..3) bin.putFloat(t[k].toFloat())
        }
        val lo = (0..2).map { k -> (0..2).minOf { p[3 * it + k].toFloat().toDouble() } }
        val hi = (0..2).map { k -> (0..2).maxOf { p[3 * it + k].toFloat().toDouble() } }
        val json = """{"asset":{"version":"2.0"},"nodes":[{"mesh":0}],"scenes":[{"nodes":[0]}],"scene":0,
            "meshes":[{"primitives":[{"attributes":{"POSITION":0,"NORMAL":1,"TANGENT":2}}]}],
            "accessors":[{"bufferView":0,"componentType":5126,"count":3,"type":"VEC3","min":[${lo.joinToString(",")}],"max":[${hi.joinToString(",")}]},
            {"bufferView":0,"byteOffset":12,"componentType":5126,"count":3,"type":"VEC3"},
            {"bufferView":0,"byteOffset":24,"componentType":5126,"count":3,"type":"VEC4"}],
            "bufferViews":[{"buffer":0,"byteLength":120,"byteStride":40}],"buffers":[{"byteLength":120}]}"""
        return GlbTestFixtures.glbWithJsonAndBin(json, bin.array())
    }

    private fun explicitMetadata(c: Case, bytes: ByteArray): ModelGeoreferenceMetadata {
        val kind = when (c.s("kind")) { "GEOGRAPHIC" -> ModelCoordinateKind.GEOGRAPHIC; "UTM" -> ModelCoordinateKind.UTM
            "SPCS" -> ModelCoordinateKind.STATE_PLANE_83; else -> ModelCoordinateKind.ECEF }
        val frame = c.s("frame")!!
        val utm = c.f["utm"]; val o = c.d("origin")
        val reference = ModelCoordinateReference(kind, frame, 2026.0, c.d("hunit")[0], c.d("vunit")[0], ModelHeightReference.ELLIPSOIDAL,
            null, utm?.get(0)?.toInt(), utm?.get(1)?.single(), c.f["spcs"]?.single()?.toInt())
        val axes = when (kind) { ModelCoordinateKind.GEOGRAPHIC -> "LONGITUDE_LATITUDE_HEIGHT"; ModelCoordinateKind.ECEF -> "ECEF_XYZ"; else -> "EAST_NORTH_HEIGHT" }
        val hash = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        return ModelGeoreferenceMetadata(reference, ModelEnuOrigin(o[0], o[1], o[2], frame, 2026.0), null, null, axes, c.s("axes")!!, hash)
    }

    private var worstPos = 0.0; private var worstNormal = 0.0; private var worstTangent = 0.0

    private fun check(c: Case, out: ByteArray) {
        val bin = GlbContainer.parse(out)!!.bin!!
        val b = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN)
        fun v(off: Int) = MeshPoint(b.getFloat(bin.contentStart + off).toDouble(), b.getFloat(bin.contentStart + off + 4).toDouble(), b.getFloat(bin.contentStart + off + 8).toDouble())
        val ep = c.d("expected_positions"); val en = c.d("expected_normals"); val et = c.d("expected_tangents")
        for (i in 0..2) {
            val o = i * 40
            val pos = v(o); val nor = v(o + 12); val tan = v(o + 24)
            val dp = (pos - MeshPoint(ep[3 * i], ep[3 * i + 1], ep[3 * i + 2])).norm()
            val an = acos(min(1.0, nor.unit().dot(MeshPoint(en[3 * i], en[3 * i + 1], en[3 * i + 2]))))
            val at = acos(min(1.0, tan.unit().dot(MeshPoint(et[3 * i], et[3 * i + 1], et[3 * i + 2]))))
            worstPos = maxOf(worstPos, dp); worstNormal = maxOf(worstNormal, an); worstTangent = maxOf(worstTangent, at)
            assertTrue("$c position $i Δ=$dp m", dp <= 1e-3)
            assertTrue("$c normal $i angle=$an rad", an <= 2e-5)
            assertTrue("$c tangent $i angle=$at rad", at <= 2e-5)
            assertEquals("$c unit normal", 1.0, nor.norm(), 1e-6); assertEquals("$c ⟂", 0.0, nor.dot(tan), 1e-6)
            assertEquals("$c handedness w kept", c.d("tangent")[3], b.getFloat(bin.contentStart + o + 36).toDouble(), 0.0)
        }
    }

    @Test fun `legacy and explicit reprojection match PROJ positions and transformed surface directions`() {
        check(cases.size == 71)
        for (c in cases) {
            val bytes = glb(c); val saved = bytes.copyOf()
            val out = if (c.s("kind") == "LEGACY") {
                val r = GlbGeoreferenceReprojector.reproject(bytes)
                assertTrue("$c: $r", r is GlbGeoreferenceReprojector.Result.Reprojected)
                (r as GlbGeoreferenceReprojector.Result.Reprojected).bytes
            } else ExplicitGlbPreparation.prepare(bytes, explicitMetadata(c, bytes), null, 10_000.0, 0.01)
            assertArrayEquals("$c source untouched", saved, bytes)
            check(c, out)
        }
        println("DirectionReferenceTest: ${cases.size} cases, worst position ${worstPos} m, normal ${worstNormal} rad, tangent ${worstTangent} rad")
    }

    /** Metric-convention normals stored with baked degree positions are ambiguous: rejected, never guessed. */
    @Test fun `oblique normals that do not follow the source-coordinate convention are rejected`() {
        for (c in cases.filter { it.s("kind") == "LEGACY" }.take(20)) {
            val good = glb(c)
            // Replace each stored normal by the METRIC face normal expressed along the source axes (east, up, south).
            val en = c.d("expected_normals")
            val bad = good.copyOf(); val bin = GlbContainer.parse(bad)!!.bin!!
            val b = ByteBuffer.wrap(bad).order(ByteOrder.LITTLE_ENDIAN)
            for (i in 0..2) {
                val west = en[3 * i]; val up = en[3 * i + 1]; val north = en[3 * i + 2]
                val metric = MeshPoint(-west, up, -north)          // (east, up, south)
                if (metric.unit().dot(MeshPoint(c.d("normal")[0], c.d("normal")[1], c.d("normal")[2])) > 0.9998) continue
                b.putFloat(bin.contentStart + 40 * i + 12, metric.x.toFloat()); b.putFloat(bin.contentStart + 40 * i + 16, metric.y.toFloat())
                b.putFloat(bin.contentStart + 40 * i + 20, metric.z.toFloat())
                b.putFloat(bin.contentStart + 40 * i + 24, 1f); b.putFloat(bin.contentStart + 40 * i + 28, 0f); b.putFloat(bin.contentStart + 40 * i + 32, 0f)
            }
            if (bad.contentEquals(good)) continue
            val saved = bad.copyOf()
            val r = GlbGeoreferenceReprojector.reproject(bad)
            if (r is GlbGeoreferenceReprojector.Result.Rejected) {
                assertEquals("$c", GlbGeoreferenceReprojector.Result.Rejected.Reason.INVALID_DIRECTION, r.reason)
            } else {
                // The tangent edit itself may be the reason for rejection; a Reprojected result would be a guess.
                error("$c: ambiguous normals were reprojected: $r")
            }
            assertArrayEquals(saved, bad)
        }
    }
}
