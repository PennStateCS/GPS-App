package io.github.pennstatecs.geokit.models.georef

import io.github.pennstatecs.geokit.models.glb.GlbContainer
import io.github.pennstatecs.geokit.models.gltf.GlbMeshWriter
import io.github.pennstatecs.geokit.models.mesh.TriangleMesh
import io.github.pennstatecs.geokit.projection.Utm
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import kotlin.random.Random

/**
 * Deterministic, bounded fuzzing of every georeferencing entry point (§16 follow-up). Inputs are mutations of
 * representative valid GLBs (legacy georeferenced with normals / tangents / UVs / colours / indices, the golden
 * fixtures, embedded explicit declarations, v1 / v2 prepared outputs, a legacy prepared output) plus mutated
 * metadata text. Most mutations are structure-aware (one JSON leaf / structure / BIN float changed, container
 * re-assembled) so they pass container validation and reach layout, CRS, provenance and direction handling.
 *
 * Asserted per case: no JVM Error, no hang (per-case wall time), source bytes never modified, documented failure
 * types only, staged preparation publishes a file iff it reports success and leaves no temp file, a GLB carrying a
 * declaration / prepared marker is never reprojected heuristically, a declaration is never read as Absent, and every
 * successful explicit preparation round-trips through PreparedReferenceReader. Outcomes are tallied and printed.
 */
class GeoreferenceFuzzTest {
    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }
    private val dir = File.createTempFile("geofuzz", "").also { it.delete(); it.mkdirs(); it.deleteOnExit() }
    private val tally = sortedMapOf<String, Int>()
    private val violations = ArrayList<String>()
    private fun count(k: String) { tally[k] = (tally[k] ?: 0) + 1 }

    // ------------------------------------------------------------------ representative inputs

    private fun legacyRich(): ByteArray {
        val lon = -75.3; val lat = 41.2
        val verts = listOf(doubleArrayOf(lon, 300.0, -lat), doubleArrayOf(lon + 1e-4, 301.0, -lat), doubleArrayOf(lon, 302.0, -(lat + 1e-4)), doubleArrayOf(lon + 1e-4, 303.0, -(lat + 1e-4)))
        val bin = ByteBuffer.allocate(160 + 32 + 16 + 12).order(ByteOrder.LITTLE_ENDIAN)
        for (v in verts) { for (k in 0..2) bin.putFloat(v[k].toFloat()); bin.putFloat(0f).putFloat(1f).putFloat(0f); bin.putFloat(1f).putFloat(0f).putFloat(0f).putFloat(1f) }
        repeat(4) { bin.putFloat(it * .25f).putFloat(1 - it * .25f) }
        repeat(4) { bin.put(10).put(20).put(30).put(40) }
        for (i in intArrayOf(0, 1, 2, 2, 1, 3)) bin.putShort(i.toShort())
        val lo = (0..2).map { k -> verts.minOf { it[k].toFloat().toDouble() } }; val hi = (0..2).map { k -> verts.maxOf { it[k].toFloat().toDouble() } }
        val json = """{"asset":{"version":"2.0"},"extensionsUsed":["KHR_materials_clearcoat"],"nodes":[{"mesh":0}],"scenes":[{"nodes":[0]}],"scene":0,
            "meshes":[{"primitives":[{"attributes":{"POSITION":0,"NORMAL":1,"TANGENT":2,"TEXCOORD_0":3,"COLOR_0":4},"indices":5,"material":0}]}],
            "materials":[{"extensions":{"KHR_materials_clearcoat":{"clearcoatFactor":0.4}}}],
            "accessors":[{"bufferView":0,"componentType":5126,"count":4,"type":"VEC3","min":[${lo.joinToString(",")}],"max":[${hi.joinToString(",")}]},
              {"bufferView":0,"byteOffset":12,"componentType":5126,"count":4,"type":"VEC3"},{"bufferView":0,"byteOffset":24,"componentType":5126,"count":4,"type":"VEC4"},
              {"bufferView":1,"componentType":5126,"count":4,"type":"VEC2"},{"bufferView":2,"componentType":5121,"normalized":true,"count":4,"type":"VEC4"},
              {"bufferView":3,"componentType":5123,"count":6,"type":"SCALAR"}],
            "bufferViews":[{"buffer":0,"byteLength":160,"byteStride":40},{"buffer":0,"byteOffset":160,"byteLength":32},{"buffer":0,"byteOffset":192,"byteLength":16},
              {"buffer":0,"byteOffset":208,"byteLength":12}],"buffers":[{"byteLength":220}]}"""
        return GlbTestFixtures.glbWithJsonAndBin(json, bin.array())
    }

    private fun withEmbedded(glb: ByteArray, meta: ModelGeoreferenceMetadata): ByteArray {
        val c = GlbContainer.parse(glb)!!; val j = JSONObject(c.text(c.json!!))
        j.getJSONObject("asset").put("extras", JSONObject().put(ModelDeclarationReader.EMBEDDED_KEY, JSONObject(ModelGeoreferenceCodec.encode(meta))))
        return c.rewriteJson(j.toString().toByteArray())
    }

    private val geoLegacyMeta = ModelGeoreferenceMetadata(ModelCoordinateReference(ModelCoordinateKind.GEOGRAPHIC, "wgs84-as-itrf2014", 2026.0, 1.0, 1.0,
        ModelHeightReference.ELLIPSOIDAL, null, null, null, null), ModelEnuOrigin(41.2, -75.3, 300.0, "wgs84-as-itrf2014", 2026.0), null, null,
        "LONGITUDE_HEIGHT_NEGATIVE_LATITUDE", "WEST_UP_NORTH", null)
    private val itrfMeta = ModelGeoreferenceMetadata(ModelCoordinateReference(ModelCoordinateKind.GEOGRAPHIC, "itrf2014", 2026.0, 1.0, 1.0,
        ModelHeightReference.ELLIPSOIDAL, null, null, null, null), ModelEnuOrigin(41.0, -75.0, 100.0, "itrf2014", 2026.0), null, null,
        "LONGITUDE_LATITUDE_HEIGHT", "WEST_UP_NORTH", null)
    private val utmMeta = ModelGeoreferenceMetadata(ModelCoordinateReference(ModelCoordinateKind.UTM, "wgs84", 2026.0, 1.0, 1.0,
        ModelHeightReference.ELLIPSOIDAL, null, 18, 'N', null), ModelEnuOrigin(41.0, -75.0, 100.0, "wgs84", 2026.0), null, null,
        "EAST_NORTH_HEIGHT", "WEST_UP_NORTH", null)

    private fun bound(m: ModelGeoreferenceMetadata, bytes: ByteArray) =
        ModelGeoreferenceMetadata(m.reference, m.origin, m.geoidModelId, m.geoidDataVersion, m.sourceAxes, m.outputAxes, sha(bytes))

    private val bases: Map<String, ByteArray> by lazy {
        val rich = legacyRich()
        val itrfTri = GlbMeshWriter.write(TriangleMesh(doubleArrayOf(-75.0, 41.0, 100.0, -74.9999, 41.0, 101.0, -75.0, 41.0001, 99.0), intArrayOf(0, 1, 2)), 1.0, 1000)
        val pr = Utm.projection(18, 'N'); val pts = listOf(41.0 to -75.0, 41.0 to -74.9999, 41.0001 to -75.0).map { pr.forward(it.first, it.second) }
        val utmTri = GlbMeshWriter.write(TriangleMesh(pts.flatMap { listOf(it.first, it.second, 100.0) }.toDoubleArray(), intArrayOf(0, 1, 2)), 1.0, 1000)
        val v1 = ExplicitGlbPreparation.prepare(rich, bound(geoLegacyMeta, rich), null, 2000.0, 0.01)
        val v2 = ExplicitGlbPreparation.prepareInFrame(itrfTri, bound(itrfMeta, itrfTri), null, "nad83-2011", 2026.0, 2000.0, 0.01)
        val legacyPrepared = (GlbGeoreferenceReprojector.reproject(rich) as GlbGeoreferenceReprojector.Result.Reprojected).bytes
        linkedMapOf("legacy-rich" to rich) + GoldenGlbs.all().filterKeys { it != "local" } + linkedMapOf(
            "embedded-geo-normals" to withEmbedded(rich, geoLegacyMeta), "embedded-itrf" to withEmbedded(itrfTri, itrfMeta),
            "embedded-utm" to withEmbedded(utmTri, utmMeta), "prepared-v1" to v1, "prepared-v2" to v2, "legacy-prepared" to legacyPrepared)
    }

    // ------------------------------------------------------------------ mutations

    private val pool: List<Any?> = listOf("NaN", "Infinity", 1e308, -1e308, -1, 0, 0.5, 2147483647, 2147483648L, -2147483649L, 9007199254740993L,
        4294967296L, -90.0001, 90.0, 180.0001, 1e-300, "", "x", "wgs84", "itrf2014", "itrf2020", "nad83-2011", "natrf2022", "wgs84-as-itrf2014",
        "unknown-frame", true, false, JSONObject.NULL, JSONArray(), JSONObject(), "WEST_UP_NORTH", "EAST_UP_SOUTH", "EAST_NORTH_HEIGHT",
        "NORTH_EAST_HEIGHT", "LONGITUDE_LATITUDE_HEIGHT", "ELLIPSOIDAL", "ORTHOMETRIC", "UNKNOWN", "NAVD88", 1, 2, 3, 2026.0, 2025.999, -2026.0,
        5126, 5123, 5125, 5121, "VEC3", "VEC4", "SCALAR", 12, 13, 40, 255, 256, 65536, "0".repeat(64), "f".repeat(63),
        JSONArray(listOf(-75.3, 300, -41.2)), JSONArray(listOf(1, 2)), "VERIFIED_BETA", "VERIFIED_LEGACY", "same-frame-vertex-reprojection")

    private class Slot(val parent: Any, val key: Any)

    private fun slots(v: Any, out: MutableList<Slot>, depth: Int = 0) {
        if (depth > 40) return
        when (v) {
            is JSONObject -> for (k in v.keys().asSequence().map { it as String }.toList()) { out += Slot(v, k); slots(v.get(k), out, depth + 1) }
            is JSONArray -> for (i in 0 until v.length()) { out += Slot(v, i); slots(v.get(i), out, depth + 1) }
        }
    }

    private fun set(s: Slot, value: Any?) { if (s.parent is JSONObject) s.parent.put(s.key as String, value) else (s.parent as JSONArray).put(s.key as Int, value) }

    private fun nested(levels: Int): Any { var v: Any = JSONArray(); repeat(levels - 1) { v = JSONArray().put(v) }; return v }

    private fun mutate(base: ByteArray, r: Random): Pair<String, ByteArray> {
        val c = GlbContainer.parse(base)!!
        val bin = c.bin?.let { base.copyOfRange(it.contentStart, it.contentStart + it.length) } ?: ByteArray(0)
        val json = JSONObject(c.text(c.json!!))
        fun rebuild(j: String = json.toString(), b: ByteArray = bin) = GlbTestFixtures.glbWithJsonAndBin(j, b)
        val op = r.nextInt(100)
        return when {
            op < 10 -> "byte-flip" to base.copyOf().also { b -> repeat(1 + r.nextInt(4)) { val i = r.nextInt(b.size); b[i] = (b[i].toInt() xor (1 shl r.nextInt(8))).toByte() } }
            op < 15 -> when (r.nextInt(4)) {
                0 -> "truncate" to base.copyOf(r.nextInt(base.size))
                1 -> "extend" to base + ByteArray(1 + r.nextInt(64))
                2 -> "total-length" to base.copyOf().also { ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN).putInt(8, r.nextInt()) }
                else -> "chunk-length" to base.copyOf().also { ByteBuffer.wrap(it).order(ByteOrder.LITTLE_ENDIAN).putInt(12, r.nextInt(base.size * 2)) }
            }
            op < 70 -> {
                val all = ArrayList<Slot>(); slots(json, all)
                val extras = json.optJSONObject("asset")?.optJSONObject("extras")
                val target = if (op < 45 && extras != null) ArrayList<Slot>().also { slots(extras, it) }.ifEmpty { all } else all
                val s = target[r.nextInt(target.size)]
                set(s, pool[r.nextInt(pool.size)])
                (if (op < 45 && extras != null) "metadata-leaf" else "json-leaf") to rebuild()
            }
            op < 80 -> {
                val all = ArrayList<Slot>(); slots(json, all); val s = all[r.nextInt(all.size)]
                when (r.nextInt(6)) {
                    0 -> { if (s.parent is JSONObject) s.parent.remove(s.key as String) else set(s, JSONObject.NULL); "remove" to rebuild() }
                    1 -> {
                        val e = json.optJSONObject("asset")?.let { a -> a.optJSONObject("extras") ?: JSONObject().also { a.put("extras", it) } }
                        val key = listOf(GlbGeoreferenceReprojector.REPROJECTION_MARKER_KEY, ExplicitGlbPreparation.PREPARED_KEY, ModelDeclarationReader.EMBEDDED_KEY)[r.nextInt(3)]
                        e?.put(key, if (r.nextBoolean()) GlbGeoreferenceReprojector.REPROJECTION_MARKER_VALUE else JSONObject().put("version", 1))
                        "inject-marker" to rebuild()
                    }
                    2 -> { set(s, nested(129 + r.nextInt(2000))); "deep-nesting" to rebuild() }
                    3 -> { set(s, "x".repeat(9 * 1024 * 1024)); "oversize-json" to rebuild() }
                    4 -> { set(s, JSONArray().put(JSONObject().put("a", 1))); "wrong-structure" to rebuild() }
                    else -> { val t = json.toString(); "duplicate-key" to rebuild(t.replaceFirst("{\"asset\"", "{\"asset\":{},\"asset\"")) }
                }
            }
            op < 95 -> {
                if (bin.size < 4) return "noop" to base
                val b = bin.copyOf(); val at = r.nextInt(b.size / 4) * 4
                val v = listOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, 1e30f, -0f, 1e-40f, 90.0001f, 180.0001f, 0f)[r.nextInt(9)]
                ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).putFloat(at, v)
                "bin-float" to rebuild(b = b)
            }
            else -> {
                val t = json.toString(); val cut = t.substring(0, r.nextInt(t.length))
                (if (r.nextBoolean()) "truncated-json" to rebuild(j = cut) else "invalid-json" to rebuild(j = t.replace('"', '\'')))
            }
        }
    }

    // ------------------------------------------------------------------ oracle

    private fun lenientExtras(glb: ByteArray): JSONObject? = try {
        val c = GlbContainer.parse(glb)!!; JSONObject(c.text(c.json!!)).optJSONObject("asset")?.optJSONObject("extras")
    } catch (e: Exception) { null }

    private fun failureType(api: String, e: Exception) = count("$api:${e.javaClass.simpleName}")

    private fun runCase(label: String, input: ByteArray) {
        val saved = input.copyOf()
        val file = File(dir, "case.glb"); file.writeBytes(input)
        val start = System.nanoTime()
        try {
            count("detector:" + GlbGeoreferenceDetector.detect(file).javaClass.simpleName)
            val extras = lenientExtras(input)
            val marked = extras != null && (extras.has(GlbGeoreferenceReprojector.REPROJECTION_MARKER_KEY) ||
                extras.has(ExplicitGlbPreparation.PREPARED_KEY) || extras.has(ModelDeclarationReader.EMBEDDED_KEY))
            val rp = GlbGeoreferenceReprojector.reproject(input)
            count("reprojector:" + rp.javaClass.simpleName)
            if (rp is GlbGeoreferenceReprojector.Result.Failed) failureType("reprojector-failed", rp.error)
            if (marked && rp is GlbGeoreferenceReprojector.Result.Reprojected) violations += "$label: marked file reprojected heuristically"
            if (rp is GlbGeoreferenceReprojector.Result.Reprojected && rp.bytes.size > input.size * 2 + 65536) violations += "$label: output ${rp.bytes.size} B"
            // Staged publication: a file iff success, no temp file left.
            val dest = File(dir, "prepared.glb"); dest.delete()
            val staged = try { ModelPreparation.reprojectLegacy(file, dest) } catch (e: IllegalArgumentException) { null }
            if ((staged is GlbGeoreferenceReprojector.Result.Reprojected) != dest.exists()) violations += "$label: staged publish mismatch ($staged)"
            if (dir.listFiles()!!.any { it.name.endsWith(".tmp") }) violations += "$label: temp file left"
            dest.delete()
            count("origin:" + (if (PreparedModelOrigin.read(file) == null) "null" else "recovered"))
            when (val d = ModelDeclarationReader.read(file, null)) {
                is ModelDeclaration.Declared -> { count("declaration:Declared"); prepareDeclared(label, input, d.metadata) }
                is ModelDeclaration.Rejected -> count("declaration:Rejected")
                ModelDeclaration.Absent -> {
                    count("declaration:Absent")
                    if (extras?.has(ModelDeclarationReader.EMBEDDED_KEY) == true) violations += "$label: declaration read as Absent"
                }
            }
            try { count("prepared:" + (if (PreparedReferenceReader.read(file) == null) "null" else "read")) }
            catch (e: Exception) {
                failureType("prepared-throws", e)
                if (e !is IllegalArgumentException) violations += "$label: PreparedReferenceReader threw ${e.javaClass.simpleName} ${e.message?.take(60)}"
            }
        } catch (t: Throwable) {
            if (t is AssertionError) throw t
            violations += "$label: ${t.javaClass.simpleName} ${t.message?.take(80)}"
        }
        val ms = (System.nanoTime() - start) / 1e6
        if (ms > slowest) slowest = ms
        if (ms > 5_000) violations += "$label: slow ${ms.toInt()} ms"
        if (!input.contentEquals(saved)) violations += "$label: source modified"
        assertArrayEquals(saved, input)
    }

    private var slowest = 0.0

    private fun prepareDeclared(label: String, input: ByteArray, meta: ModelGeoreferenceMetadata) {
        val out = try {
            if (meta.origin.frameId == "itrf2014" && meta.origin.epochYear != null)
                ExplicitGlbPreparation.prepareInFrame(input, meta, null, "nad83-2011", meta.origin.epochYear!!, 2000.0, 0.01)
            else ExplicitGlbPreparation.prepare(input, meta, null, 2000.0, 0.01)
        } catch (e: Exception) {
            failureType("explicit-throws", e)
            if (e !is IllegalArgumentException) violations += "$label: explicit preparation threw ${e.javaClass.simpleName}"
            return
        }
        count("explicit:prepared")
        val f = File(dir, "out.glb"); f.writeBytes(out)
        try { if (PreparedReferenceReader.read(f) == null) violations += "$label: prepared output has no provenance" }
        catch (e: Exception) { violations += "$label: prepared output unreadable ${e.javaClass.simpleName} ${e.message}" }
    }

    @Test fun `georeferencing entry points survive structure-aware mutation`() {
        val r = Random(0x6E0C0001)
        // Default keeps the suite fast; GEOKIT_FUZZ_CASES_PER_BASE=900 reproduces the recorded full run (10,812 cases).
        val perBase = System.getenv("GEOKIT_FUZZ_CASES_PER_BASE")?.toIntOrNull() ?: 150
        val ops = sortedMapOf<String, Int>()
        val t0 = System.nanoTime()
        for ((name, base) in bases) {
            runCase("$name/original", base)
            repeat(perBase) { i ->
                val (op, m) = mutate(base, r)
                ops[op] = (ops[op] ?: 0) + 1
                runCase("$name/$op#$i", m)
            }
        }
        val total = bases.size * (perBase + 1)
        println("GeoreferenceFuzzTest: seed 0x6E0C0001, ${bases.size} bases, $total cases, ${(System.nanoTime() - t0) / 1_000_000} ms, slowest ${"%.1f".format(slowest)} ms")
        println("  operations: $ops")
        println("  outcomes: $tally")
        assertTrue(violations.take(20).joinToString("\n", "${violations.size} violations:\n"), violations.isEmpty())
        // Coverage: mutations must get past container validation into the deeper paths.
        val deep = (tally["reprojector:Rejected"] ?: 0) + (tally["reprojector:Reprojected"] ?: 0) + (tally["reprojector:NotGeoreferenced"] ?: 0)
        assertTrue("deep reprojector coverage $deep / $total", deep > total / 2)
        assertTrue("explicit preparation reached", (tally["explicit:prepared"] ?: 0) >= total / 60)
        assertTrue("declarations rejected", (tally["declaration:Rejected"] ?: 0) >= total / 5)
        assertTrue("prepared provenance read", (tally["prepared:read"] ?: 0) >= total / 40)
    }

    @Test fun `metadata codec accepts or rejects mutated text with IllegalArgumentException only`() {
        val r = Random(0x6E0C0002)
        val texts = listOf(geoLegacyMeta, itrfMeta, utmMeta).map { ModelGeoreferenceCodec.encode(it) }
        var accepted = 0; var rejected = 0
        repeat(6000) {
            val base = texts[r.nextInt(texts.size)]
            val text = if (r.nextBoolean()) {
                val j = JSONObject(base); val all = ArrayList<Slot>(); slots(j, all)
                val s = all[r.nextInt(all.size)]
                if (r.nextInt(5) == 0 && s.parent is JSONObject) s.parent.remove(s.key as String) else set(s, pool[r.nextInt(pool.size)])
                j.toString()
            } else base.toCharArray().also { ch -> repeat(1 + r.nextInt(3)) { ch[r.nextInt(ch.size)] = "{}[]\",:0x-.e\\ ".random(r) } }.concatToString()
            try {
                val m = ModelGeoreferenceCodec.decode(text)
                assertEquals("round trip", ModelGeoreferenceCodec.encode(m), ModelGeoreferenceCodec.encode(ModelGeoreferenceCodec.decode(ModelGeoreferenceCodec.encode(m))))
                accepted++
            } catch (e: IllegalArgumentException) { rejected++ }
        }
        println("GeoreferenceFuzzTest codec: seed 0x6E0C0002, 6000 cases, accepted $accepted, rejected $rejected")
        assertTrue(rejected > 3000)
    }
}
