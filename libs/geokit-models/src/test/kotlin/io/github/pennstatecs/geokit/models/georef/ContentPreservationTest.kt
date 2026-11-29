package io.github.pennstatecs.geokit.models.georef

import io.github.pennstatecs.geokit.models.glb.GlbContainer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

/**
 * §10: legacy and explicit preparation change ONLY the intended content. JSON: identical except the rewritten
 * POSITION accessors' min/max and asset.extras provenance (and the removed embedded declaration). BIN: identical
 * except the POSITION / NORMAL / TANGENT xyz bytes of the rewritten elements (tangent w kept). Materials, textures,
 * samplers, image bytes, UVs, colours, indices, names, node / mesh extras and unrelated BIN ranges are untouched.
 */
class ContentPreservationTest {
    private val png = ByteArray(67) { (it * 37 + 11).toByte() }.also { "\u0089PNG\r\n\u001a\n".forEachIndexed { i, c -> it[i] = c.code.toByte() } }

    /** 4 vertices (2 triangles) in the legacy convention; interleaved P/N/T (stride 40), separate UV, COLOR, index, image views. */
    private fun fixture(volume: Boolean = false): Pair<ByteArray, IntArray> {
        val lon = -75.3; val lat = 41.2
        val verts = listOf(doubleArrayOf(lon, 300.0, -lat), doubleArrayOf(lon + 1e-4, 301.0, -lat), doubleArrayOf(lon, 302.0, -(lat + 1e-4)), doubleArrayOf(lon + 1e-4, 303.0, -(lat + 1e-4)))
        val inter = ByteBuffer.allocate(160).order(ByteOrder.LITTLE_ENDIAN)
        for (v in verts) { for (k in 0..2) inter.putFloat(v[k].toFloat()); inter.putFloat(0f).putFloat(1f).putFloat(0f); inter.putFloat(1f).putFloat(0f).putFloat(0f).putFloat(-1f) }
        val uv = ByteBuffer.allocate(32).order(ByteOrder.LITTLE_ENDIAN).apply { repeat(4) { putFloat(it * .25f).putFloat(1 - it * .25f) } }
        val col = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN).apply { repeat(4) { put(10).put(20).put(30).put((40 + it).toByte()) } }
        val idx = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN).apply { for (i in intArrayOf(0, 1, 2, 2, 1, 3)) putShort(i.toShort()) }
        val bin = ByteArray(160 + 32 + 16 + 12 + 68)
        inter.array().copyInto(bin, 0); uv.array().copyInto(bin, 160); col.array().copyInto(bin, 192); idx.array().copyInto(bin, 208); png.copyInto(bin, 220)
        val lo = (0..2).map { k -> verts.minOf { it[k].toFloat().toDouble() } }; val hi = (0..2).map { k -> verts.maxOf { it[k].toFloat().toDouble() } }
        val ext = if (volume) """"extensionsUsed":["KHR_materials_volume"],""" else """"extensionsUsed":["KHR_texture_transform","KHR_materials_clearcoat"],"""
        val matExt = if (volume) """"extensions":{"KHR_materials_volume":{"thicknessFactor":0.5}}""" else """"extensions":{"KHR_materials_clearcoat":{"clearcoatFactor":0.4}}"""
        val json = """{"asset":{"version":"2.0","generator":"preservation-fixture"},$ext
            "nodes":[{"mesh":0,"name":"Site","extras":{"note":"keep"}}],"scenes":[{"nodes":[0],"name":"Main"}],"scene":0,
            "meshes":[{"name":"Terrain","extras":{"k":1},"primitives":[{"attributes":{"POSITION":0,"NORMAL":1,"TANGENT":2,"TEXCOORD_0":3,"COLOR_0":4},"indices":5,"material":0}]}],
            "materials":[{"name":"Ground","pbrMetallicRoughness":{"baseColorTexture":{"index":0,"extensions":{"KHR_texture_transform":{"scale":[2,2]}}},"metallicFactor":0.1},$matExt}],
            "textures":[{"source":0,"sampler":0}],"samplers":[{"magFilter":9729,"wrapS":33648}],"images":[{"bufferView":4,"mimeType":"image/png"}],
            "accessors":[{"bufferView":0,"componentType":5126,"count":4,"type":"VEC3","min":[${lo.joinToString(",")}],"max":[${hi.joinToString(",")}]},
              {"bufferView":0,"byteOffset":12,"componentType":5126,"count":4,"type":"VEC3"},{"bufferView":0,"byteOffset":24,"componentType":5126,"count":4,"type":"VEC4"},
              {"bufferView":1,"componentType":5126,"count":4,"type":"VEC2"},{"bufferView":2,"componentType":5121,"normalized":true,"count":4,"type":"VEC4"},
              {"bufferView":3,"componentType":5123,"count":6,"type":"SCALAR"}],
            "bufferViews":[{"buffer":0,"byteLength":160,"byteStride":40},{"buffer":0,"byteOffset":160,"byteLength":32},{"buffer":0,"byteOffset":192,"byteLength":16},
              {"buffer":0,"byteOffset":208,"byteLength":12},{"buffer":0,"byteOffset":220,"byteLength":67}],"buffers":[{"byteLength":${bin.size}}]}"""
        // Rewritten byte ranges in the BIN: xyz of P, N, T for each element (w at +36 is kept).
        val rewritten = (0 until 4).flatMap { i -> listOf(40 * i until 40 * i + 12, 40 * i + 12 until 40 * i + 24, 40 * i + 24 until 40 * i + 36).flatMap { it.toList() } }.toIntArray()
        return GlbTestFixtures.glbWithJsonAndBin(json, bin) to rewritten
    }

    private fun compare(input: ByteArray, output: ByteArray, rewritten: IntArray, extraKeys: Set<String>) {
        val a = GlbContainer.parse(input)!!; val b = GlbContainer.parse(output)!!
        val ja = JSONObject(a.text(a.json!!)); val jb = JSONObject(b.text(b.json!!))
        // Accessor 0 bounds and asset.extras are the intended JSON changes.
        val accA = ja.getJSONArray("accessors").getJSONObject(0); val accB = jb.getJSONArray("accessors").getJSONObject(0)
        for (k in listOf("min", "max")) { accA.remove(k); accB.remove(k) }
        val extrasB = jb.getJSONObject("asset").optJSONObject("extras")!!
        assertTrue("only provenance keys added: ${extrasB.keyList()}", extrasB.keyList().all { it in extraKeys })
        jb.getJSONObject("asset").remove("extras"); ja.getJSONObject("asset").remove("extras")
        assertEquals(canonical(ja), canonical(jb))
        // BIN: every byte outside the rewritten ranges is identical.
        val binA = a.bytes(a.bin!!); val binB = b.bytes(b.bin!!)
        assertEquals(binA.size, binB.size)
        val changedOutside = binA.indices.filter { it !in rewritten && binA[it] != binB[it] }
        assertTrue("unrelated BIN bytes changed at $changedOutside", changedOutside.isEmpty())
        assertArrayEquals("image bytes", png, binB.copyOfRange(220, 287))
        for (i in 0 until 4) assertEquals("tangent w", -1f, ByteBuffer.wrap(binB).order(ByteOrder.LITTLE_ENDIAN).getFloat(40 * i + 36), 0f)
    }

    /** android-json (the compile-time org.json) has no keySet(); keys() is a raw Iterator. */
    private fun JSONObject.keyList(): List<String> = keys().asSequence().map { it as String }.toList()

    private fun canonical(v: Any?): String = when (v) {
        is JSONObject -> v.keyList().sorted().joinToString(",", "{", "}") { "\"$it\":" + canonical(v.get(it)) }
        is JSONArray -> (0 until v.length()).joinToString(",", "[", "]") { canonical(v.get(it)) }
        is Number -> v.toDouble().toString()
        else -> JSONObject.quote(v.toString())
    }

    private fun GlbContainer.bytes(chunk: GlbContainer.Chunk) = bytes.copyOfRange(chunk.contentStart, chunk.contentStart + chunk.length)

    @Test fun `legacy reprojection rewrites only positions, normals, tangents and provenance`() {
        val (input, rewritten) = fixture(); val saved = input.copyOf()
        val r = GlbGeoreferenceReprojector.reproject(input) as GlbGeoreferenceReprojector.Result.Reprojected
        assertArrayEquals(saved, input)
        compare(input, r.bytes, rewritten, setOf(GlbGeoreferenceReprojector.REPROJECTION_MARKER_KEY, "surrealarReprojectionOrigin"))
    }

    @Test fun `explicit preparation rewrites only positions, normals, tangents and provenance`() {
        val (input, rewritten) = fixture(); val saved = input.copyOf()
        val hash = MessageDigest.getInstance("SHA-256").digest(input).joinToString("") { "%02x".format(it) }
        val meta = ModelGeoreferenceMetadata(ModelCoordinateReference(ModelCoordinateKind.GEOGRAPHIC, "wgs84-as-itrf2014", 2026.0, 1.0, 1.0,
            ModelHeightReference.ELLIPSOIDAL, null, null, null, null), ModelEnuOrigin(41.2, -75.3, 300.0, "wgs84-as-itrf2014", 2026.0), null, null,
            "LONGITUDE_HEIGHT_NEGATIVE_LATITUDE", "WEST_UP_NORTH", hash)
        val out = ExplicitGlbPreparation.prepare(input, meta, null, 1000.0, 0.001)
        assertArrayEquals(saved, input)
        compare(input, out, rewritten, setOf(ExplicitGlbPreparation.PREPARED_KEY))
    }

    /** Regression (2026-11-29): KHR_materials_volume distances are model units; reprojection would silently change them. */
    @Test fun `distance-bearing material extensions are rejected, source untouched`() {
        val (input, _) = fixture(volume = true); val saved = input.copyOf()
        val r = GlbGeoreferenceReprojector.reproject(input)
        assertTrue("$r", r is GlbGeoreferenceReprojector.Result.Rejected &&
            r.reason == GlbGeoreferenceReprojector.Result.Rejected.Reason.UNSUPPORTED_LAYOUT)
        assertArrayEquals(saved, input)
    }
}
