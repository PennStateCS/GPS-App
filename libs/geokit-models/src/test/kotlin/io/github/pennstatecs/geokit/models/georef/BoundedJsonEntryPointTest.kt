package io.github.pennstatecs.geokit.models.georef

import io.github.pennstatecs.geokit.models.gltf.GlbMeshReader
import io.github.pennstatecs.geokit.models.gltf.GltfFactsReader
import io.github.pennstatecs.geokit.models.gltf.GltfUris
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/**
 * Every public geokit-models entry point that parses externally supplied JSON fails with its documented failure
 * (exception type or result), never a JVM Error, for: deep nesting; nesting hidden from a naive double-quote
 * scanner by org.json's lenient syntax (single-quoted strings, comments); and other non-standard JSON.
 * Regression (2026-11-29): only GlbMeshReader was bounded, and its scanner was bypassable.
 */
class BoundedJsonEntryPointTest {
    private fun deep(n: Int) = "[".repeat(n) + "]".repeat(n)

    /** asset.extras payloads: each would reach the recursive parser at depth > 128. */
    private val payloads = mapOf(
        "deep" to """{"x":${deep(200_000)}}""",
        "single-quote bypass" to """{'"':${deep(200_000)}}""",
        "line-comment bypass" to "{\"x\":1 // \"\n,\"y\":${deep(200_000)}}",
        "block-comment bypass" to """{"x":1 /* " */,"y":${deep(200_000)}}""",
        "hash-comment bypass" to "{\"x\":1 # \"\n,\"y\":${deep(200_000)}}",
        "just over the limit" to """{"x":${deep(128)}}""",
    )
    /** Non-standard but shallow JSON: org.json accepts it, the strict validator rejects it. */
    private val nonStandard = mapOf(
        "single quotes" to """{'a':1}""", "comment" to """{"a":1 /* c */}""", "unquoted key" to """{a:1}""",
        "trailing comma" to """{"a":1,}""", "duplicate key" to """{"a":1,"a":2}""", "trailing content" to """{"a":1} x""",
        "control char" to "{\"a\":\"x\u0001\"}", "bad escape" to """{"a":"\q"}""", "leading zero" to """{"a":01}""",
        "hex number" to """{"a":0x10}""", "semicolon separator" to """{"a":1;"b":2}""",
    )

    private fun gltf(extras: String) = """{"asset":{"version":"2.0","extras":$extras},"scene":0,"scenes":[{"nodes":[0]}],"nodes":[{"mesh":0}],
        "meshes":[{"primitives":[{"attributes":{"POSITION":0}}]}],
        "accessors":[{"bufferView":0,"componentType":5126,"count":3,"type":"VEC3","min":[-75.3,100,-41.2001],"max":[-75.2999,100,-41.2]}],
        "bufferViews":[{"buffer":0,"byteLength":36}],"buffers":[{"byteLength":36}]}"""
    private val bin = java.nio.ByteBuffer.allocate(36).order(java.nio.ByteOrder.LITTLE_ENDIAN).apply {
        putFloat(-75.3f).putFloat(100f).putFloat(-41.2f); putFloat(-75.2999f).putFloat(100f).putFloat(-41.2f); putFloat(-75.3f).putFloat(100f).putFloat(-41.2001f)
    }.array()
    private fun temp(bytes: ByteArray, ext: String = ".glb") = File.createTempFile("bounded", ext).also { it.writeBytes(bytes); it.deleteOnExit() }

    private val problems = ArrayList<String>()

    /** Runs [block]; records a JVM Error (e.g. StackOverflowError) or a failed expectation. Documented exceptions pass. */
    private fun noError(label: String, block: () -> Unit) {
        try { block() } catch (e: AssertionError) { problems += "$label: ${e.message}" }
        catch (e: Exception) { /* documented exception path */ } catch (t: Throwable) { problems += "$label threw ${t.javaClass.simpleName}" }
    }

    private fun checkAll(label: String, extras: String, expectFailure: Boolean) {
        val glb = GlbTestFixtures.glbWithJsonAndBin(gltf(extras), bin); val saved = glb.copyOf(); val file = temp(glb)
        noError("$label GlbMeshReader") { GlbMeshReader.read(glb, 100, 100); if (expectFailure) fail("$label: mesh reader accepted") }
        noError("$label detector") {
            val r = GlbGeoreferenceDetector.detect(file)
            if (expectFailure) assertTrue("$label detector: $r", r is GlbGeoreferenceDetector.Result.Rejected)
        }
        noError("$label reprojector") {
            val r = GlbGeoreferenceReprojector.reproject(glb)
            if (expectFailure) assertTrue("$label reprojector: $r", r is GlbGeoreferenceReprojector.Result.Failed)
        }
        noError("$label explicit") {
            val meta = ModelGeoreferenceMetadata(ModelCoordinateReference(ModelCoordinateKind.GEOGRAPHIC, "wgs84", 2026.0, 1.0, 1.0,
                ModelHeightReference.ELLIPSOIDAL, null, null, null, null), ModelEnuOrigin(41.2, -75.3, 100.0, "wgs84", 2026.0), null, null,
                "LONGITUDE_HEIGHT_NEGATIVE_LATITUDE", "WEST_UP_NORTH", null)
            try { ExplicitGlbPreparation.prepare(glb, meta, null, 1000.0, 0.01); if (expectFailure) fail("$label: explicit accepted") }
            catch (e: IllegalArgumentException) { }
        }
        noError("$label declaration") {
            val r = ModelDeclarationReader.read(file, null)
            if (expectFailure) assertTrue("$label declaration must not be Absent: $r", r is ModelDeclaration.Rejected)
        }
        noError("$label prepared reader") {
            try { PreparedReferenceReader.read(file); if (expectFailure) fail("$label: prepared reader accepted") } catch (e: IllegalArgumentException) { }
        }
        noError("$label prepared origin") { if (expectFailure) assertNull(PreparedModelOrigin.read(file)) }
        noError("$label facts") { val f = GltfFactsReader.read(file); if (expectFailure) assertNotNull("$label facts", f.parseError) }
        noError("$label facts .gltf") { val f = GltfFactsReader.read(temp(gltf(extras).toByteArray(), ".gltf")); if (expectFailure) assertNotNull(f.parseError) }
        noError("$label uris") { val r = GltfUris.externalResourceUris(gltf(extras)); if (expectFailure) assertTrue(r.isFailure) }
        noError("$label codec") {
            try { ModelGeoreferenceCodec.decode(extras); if (expectFailure) fail("$label: codec accepted") } catch (e: IllegalArgumentException) { }
        }
        assertArrayEquals("$label: source bytes untouched", saved, glb)
    }

    @Test fun `deep and scanner-bypassing nesting fails closed at every entry point`() {
        for ((label, extras) in payloads) checkAll(label, extras, expectFailure = true)
        assertTrue(report(), problems.isEmpty())
    }

    private fun report() = problems.joinToString(separator = "; ", prefix = "${problems.size} problems: ")

    @Test fun `non-standard JSON is rejected consistently at every entry point`() {
        for ((label, extras) in nonStandard) checkAll(label, extras, expectFailure = true)
        assertTrue(report(), problems.isEmpty())
    }

    @Test fun `nesting at the limit is still accepted`() {
        // 128 levels total: root object + asset + extras + 125 arrays.
        val glb = GlbTestFixtures.glbWithJsonAndBin(gltf("""{"x":${deep(125)}}"""), bin)
        assertTrue(GlbMeshReader.read(glb, 100, 100).triangleCount == 1)
        assertTrue(GltfFactsReader.read(temp(glb)).parseError == null)
    }
}
