package app.surrealar.ui.models

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ModelBundleStorageTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun `prepared bundle distinguishes render, source, prepared and total storage`() {
        val root = tmp.newFolder("models"); val bundle = File(root, "glb_site").also { it.mkdir() }
        val source = File(bundle, "site.glb").also { it.writeBytes(ByteArray(1000)) }
        val prepared = File(bundle, "prepared.glb").also { it.writeBytes(ByteArray(1100)) }
        File(bundle, "preparation.json").writeBytes(ByteArray(300))
        val s = ModelBundleStorage.measure(source, prepared, root)
        assertEquals(1100, s.renderBytes); assertEquals(1000, s.sourceBytes); assertEquals(1100L, s.preparedBytes); assertEquals(2400, s.bundleBytes)
        assertEquals("renderBytes=1100 sourceBytes=1000 preparedBytes=1100 bundleBytes=2400", s.logFields())
    }

    @Test fun `ordinary bundle and legacy flat file`() {
        val root = tmp.newFolder("models"); val bundle = File(root, "glb_box").also { it.mkdir() }
        val glb = File(bundle, "box.glb").also { it.writeBytes(ByteArray(500)) }
        val s = ModelBundleStorage.measure(glb, glb, root)
        assertNull(s.preparedBytes); assertEquals(500, s.bundleBytes); assertEquals(500, s.renderBytes)
        val flat = File(root, "old.glb").also { it.writeBytes(ByteArray(700)) }
        assertEquals(700, ModelBundleStorage.measure(flat, flat, root).bundleBytes)
    }
}
