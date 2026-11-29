package app.surrealar.ui.models

import app.surrealar.util.GlbTestFixtures
import io.github.pennstatecs.geokit.models.georef.GlbGeoreferenceReprojector
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.security.MessageDigest

/** §14 managed GLB bundles: source retention, separate prepared file, manifest fingerprints, failure cleanup. */
@RunWith(RobolectricTestRunner::class)
class ManagedGlbImportTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun sha(f: File) = MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString("") { "%02x".format(it) }
    private val geo = GlbTestFixtures.glbGeoreferenced(listOf(floatArrayOf(-77.501f, 120.5f, -40.201f), floatArrayOf(-77.499f, 121.5f, -40.199f), floatArrayOf(-77.5f, 121f, -40.2f)))

    private fun bundle(bytes: ByteArray, name: String = "site.glb"): File {
        val dir = tmp.newFolder(); return File(dir, name).also { it.writeBytes(bytes) }
    }

    @Test fun `a legacy georeferenced import keeps the source and publishes a separate prepared file with a manifest`() {
        val src = bundle(geo); val original = src.readBytes()
        val out = ManagedGlbImport.prepare(src, 10_000_000)
        assertArrayEquals("source retained byte for byte", original, src.readBytes())
        assertNotEquals(src.canonicalFile, out.renderFile.canonicalFile)
        assertEquals(src.parentFile, out.renderFile.parentFile)
        assertNotNull(out.location)
        val manifest = JSONObject(File(src.parentFile, "preparation.json").readText())
        assertEquals(sha(src), manifest.getString("sourceSha256")); assertEquals(sha(out.renderFile), manifest.getString("preparedSha256"))
        assertEquals(src.name, manifest.getString("source")); assertEquals(out.renderFile.name, manifest.getString("prepared"))
        assertEquals(true, manifest.getBoolean("referenceAssumed"))
        assertTrue("no temp files left", src.parentFile!!.listFiles()!!.none { it.name.endsWith(".tmp") })
    }

    @Test fun `an ordinary local model is used as imported, with no extra files`() {
        val local = GlbTestFixtures.glbGeoreferenced(listOf(floatArrayOf(0f, 0f, 0f), floatArrayOf(1f, 2f, 3f), floatArrayOf(2f, 1f, 0f)))
        val src = bundle(local)
        val out = ManagedGlbImport.prepare(src, 10_000_000)
        assertEquals(src, out.renderFile); assertNull(out.location)
        assertEquals(listOf(src.name), src.parentFile!!.list()!!.toList())
    }

    @Test fun `a prepared file over the render budget is removed with its manifest and the source kept`() {
        val src = bundle(geo); val original = src.readBytes()
        assertThrows(IllegalArgumentException::class.java) { ManagedGlbImport.prepare(src, 10) }
        assertArrayEquals(original, src.readBytes())
        assertEquals("only the source remains", listOf(src.name), src.parentFile!!.list()!!.toList())
    }

    @Test fun `a rejected reprojection publishes nothing`() {
        // Plausibly georeferenced but a non-identity node transform: rejected, no prepared file or manifest.
        val glb = GlbTestFixtures.parse(geo)
        val json = JSONObject(glb.json!!).put("nodes", org.json.JSONArray("""[{"mesh":0,"translation":[1,0,0]}]"""))
            .put("scenes", org.json.JSONArray("""[{"nodes":[0]}]""")).put("scene", 0)
        val src = bundle(GlbTestFixtures.glbWithJsonAndBin(json.toString(), glb.bin!!))
        val out = ManagedGlbImport.prepare(src, 10_000_000)
        assertEquals(src, out.renderFile); assertNull(out.location)
        assertEquals(listOf(src.name), src.parentFile!!.list()!!.toList())
    }

    @Test fun `an already prepared legacy file is recovered, not prepared again`() {
        val first = ManagedGlbImport.prepare(bundle(geo), 10_000_000)
        val again = bundle(first.renderFile.readBytes(), "prepared.glb")
        val out = ManagedGlbImport.prepare(again, 10_000_000)
        assertEquals(again, out.renderFile); assertNotNull(out.location)
        assertEquals(listOf("prepared.glb"), again.parentFile!!.list()!!.toList())
        assertTrue(GlbGeoreferenceReprojector.reproject(again.readBytes()) is GlbGeoreferenceReprojector.Result.NotGeoreferenced)
    }

    @Test fun `provenance writes are atomic and never overwrite`() {
        val dir = tmp.newFolder(); val target = File(dir, "preparation.json")
        ManagedGlbImport.writeAtomically(target, """{"a":1}""")
        assertEquals("""{"a":1}""", target.readText())
        assertThrows(IllegalStateException::class.java) { ManagedGlbImport.writeAtomically(target, "x") }
        assertEquals("""{"a":1}""", target.readText())
        assertFalse(dir.listFiles()!!.any { it.name.endsWith(".tmp") })
    }
}
