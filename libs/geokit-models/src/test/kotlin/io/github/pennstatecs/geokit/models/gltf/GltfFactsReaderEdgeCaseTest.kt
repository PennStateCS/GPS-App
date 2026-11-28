package io.github.pennstatecs.geokit.models.gltf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64

/**
 * glTF JSON edge cases of [GltfFactsReader]. Expected counts follow the glTF 2.0 primitive-mode
 * definitions (triangles n/3, strip and fan n-2, points/lines 0 triangles); bounds are hand-computed
 * from the node transforms; quantized min/max follow KHR_mesh_quantization normalisation.
 */
class GltfFactsReaderEdgeCaseTest {

    @get:Rule val tmp = TemporaryFolder()

    private fun write(name: String, text: String): File = File(tmp.root, name).also { it.writeText(text) }
    private fun write(name: String, bytes: ByteArray): File = File(tmp.root, name).also { it.writeBytes(bytes) }

    private fun pngHeader(w: Int, h: Int): ByteArray {
        val bb = ByteBuffer.allocate(33).order(ByteOrder.BIG_ENDIAN)
        bb.put(byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 0x0D, 0x0A, 0x1A, 0x0A))
        bb.putInt(13); bb.put("IHDR".toByteArray()); bb.putInt(w); bb.putInt(h)
        return bb.array()
    }

    private val unitAccessor = """{"count":4,"min":[0,0,0],"max":[1,1,1]}"""

    private fun meshDoc(prims: String, accessors: String, nodes: String = """[{"mesh":0}]""", extra: String = "") =
        """{"asset":{"version":"2.0"},"accessors":$accessors,"meshes":[{"primitives":$prims}],"nodes":$nodes$extra}"""

    @Test
    fun `triangle counts follow the primitive mode`() {
        val acc = """[$unitAccessor,{"count":12}]"""
        val prims = """[{"attributes":{"POSITION":0},"indices":1},{"attributes":{"POSITION":0},"indices":1,"mode":5},
            {"attributes":{"POSITION":0},"indices":1,"mode":6},{"attributes":{"POSITION":0},"mode":0},
            {"attributes":{"POSITION":0},"mode":1},{"attributes":{"POSITION":0},"mode":5}]"""
        val f = GltfFactsReader.read(write("modes.gltf", meshDoc(prims, acc)))
        assertNull(f.parseError)
        // 12/3 + (12-2) + (12-2) + 0 + 0 + (4-2)
        assertEquals(4L + 10 + 10 + 0 + 0 + 2, f.triangleCount)
        assertEquals(6L * 4, f.vertexCount)
    }

    @Test
    fun `unknown POSITION or count makes the totals unknown`() {
        val noPos = GltfFactsReader.read(write("nopos.gltf", meshDoc("""[{"attributes":{}}]""", "[]")))
        assertNull(noPos.triangleCount)
        assertNull(noPos.vertexCount)
        assertNull(noPos.bounds)
        val noCount = GltfFactsReader.read(write("nocount.gltf", meshDoc("""[{"attributes":{"POSITION":0}}]""", """[{"min":[0,0,0],"max":[1,1,1]}]""")))
        assertNull(noCount.triangleCount)
        assertNotNull(noCount.bounds)
        // An index accessor without count leaves the triangle total unknown too.
        val badIdx = GltfFactsReader.read(write("badidx.gltf",
            meshDoc("""[{"attributes":{"POSITION":0},"indices":1}]""", """[$unitAccessor,{}]""")))
        assertNull(badIdx.triangleCount)
        assertNull(badIdx.vertexCount)   // totals are reported only when every count is known
    }

    @Test
    fun `node matrix places the bounds and short or non-finite min-max are ignored`() {
        val nodes = """[{"mesh":0,"matrix":[2,0,0,0, 0,2,0,0, 0,0,2,0, 10,20,30,1]}]"""
        val f = GltfFactsReader.read(write("matrix.gltf", meshDoc("""[{"attributes":{"POSITION":0}}]""", "[$unitAccessor]", nodes)))
        val b = f.bounds!!
        assertEquals(10.0, b.minX, 1e-12); assertEquals(20.0, b.minY, 1e-12); assertEquals(30.0, b.minZ, 1e-12)
        assertEquals(12.0, b.maxX, 1e-12); assertEquals(22.0, b.maxY, 1e-12); assertEquals(32.0, b.maxZ, 1e-12)
        val short = GltfFactsReader.read(write("short.gltf",
            meshDoc("""[{"attributes":{"POSITION":0}}]""", """[{"count":3,"min":[0,0],"max":[1,1,1]}]""")))
        assertNull(short.bounds)
        assertEquals(1L, short.triangleCount)
        val nan = GltfFactsReader.read(write("nan.gltf",
            meshDoc("""[{"attributes":{"POSITION":0}}]""", """[{"count":3,"min":[0,0,0],"max":[1,"x",1]}]""")))
        assertNull(nan.bounds)
    }

    @Test
    fun `normalized quantized positions are de-normalized per component type`() {
        val acc = """[{"count":3,"normalized":true,"componentType":5121,"min":[0,0,0],"max":[255,51,255]},
            {"count":3,"normalized":true,"componentType":5120,"min":[-128,-127,0],"max":[127,127,127]},
            {"count":3,"normalized":true,"componentType":5123,"min":[0,0,0],"max":[65535,65535,65535]},
            {"count":3,"normalized":true,"componentType":5122,"min":[0,0,0],"max":[32767,32767,32767]},
            {"count":3,"normalized":true,"componentType":5126,"min":[0,0,0],"max":[3,3,3]}]"""
        fun boundsOf(i: Int): GltfBounds = GltfFactsReader.read(
            write("q$i.gltf", meshDoc("""[{"attributes":{"POSITION":$i}}]""", acc)),
        ).bounds!!
        val u8 = boundsOf(0)
        assertEquals(1.0, u8.maxX, 1e-12); assertEquals(0.2, u8.maxY, 1e-12)
        val s8 = boundsOf(1)
        assertEquals(-1.0, s8.minX, 1e-12)   // -128/127 clamps to -1
        assertEquals(-1.0, s8.minY, 1e-12)
        assertEquals(1.0, boundsOf(2).maxX, 1e-12)
        assertEquals(1.0, boundsOf(3).maxX, 1e-12)
        assertEquals(3.0, boundsOf(4).maxX, 1e-12)   // float: no scaling
    }

    @Test
    fun `cyclic node graphs terminate and every node on the cycle counts once per visit`() {
        val nodes = """[{"mesh":0,"children":[1]},{"mesh":0,"children":[0]}]"""
        val f = GltfFactsReader.read(write("cycle.gltf",
            meshDoc("""[{"attributes":{"POSITION":0}}]""", "[$unitAccessor]", nodes, ""","scenes":[{"nodes":[0]}]""")))
        assertNull(f.parseError)
        assertEquals(8L, f.vertexCount)   // node 0 then node 1; the edge back to 0 is cut
    }

    @Test
    fun `scene selection falls back to the first scene and to parentless nodes`() {
        val nodes = """[{"mesh":0,"translation":[100,0,0]},{"mesh":0}]"""
        val badScene = GltfFactsReader.read(write("scene.gltf",
            meshDoc("""[{"attributes":{"POSITION":0}}]""", "[$unitAccessor]", nodes, ""","scene":5,"scenes":[{"nodes":[1]}]""")))
        assertEquals(0.0, badScene.bounds!!.minX, 1e-12)
        assertEquals(4L, badScene.vertexCount)
        val noScenes = GltfFactsReader.read(write("noscene.gltf",
            meshDoc("""[{"attributes":{"POSITION":0}}]""", "[$unitAccessor]", """[{"mesh":0,"children":[1]},{"mesh":0,"translation":[0,5,0]}]""")))
        assertEquals(8L, noScenes.vertexCount)   // only node 0 is a root; node 1 via the child edge
        assertEquals(6.0, noScenes.bounds!!.maxY, 1e-12)
    }

    @Test
    fun `extension lists, BOM and version checks`() {
        val doc = "﻿  " + """{"asset":{"version":"2.1"},"extensionsUsed":["KHR_a","","KHR_b"],"extensionsRequired":["KHR_a"]}"""
        val f = GltfFactsReader.read(write("ext.gltf", doc))
        assertNull(f.parseError)
        assertEquals(listOf("KHR_a", "KHR_b"), f.extensionsUsed)
        assertEquals(listOf("KHR_a"), f.extensionsRequired)
        assertEquals(0, f.textureCount)
        assertEquals(0, f.maxTextureSidePx)
        assertEquals(0L, f.estimatedTextureBytes)
        val v1 = GltfFactsReader.read(write("v1.gltf", """{"asset":{"version":"1.0"}}       """))
        assertEquals("Unsupported glTF version 1.0", v1.parseError)
        val noAsset = GltfFactsReader.read(write("noasset.gltf", """{"nodes":[]}                    """))
        assertNull(noAsset.parseError)
        val text = GltfFactsReader.read(write("text.gltf", "this is not json at all, really"))
        assertEquals("Not a glTF or GLB file", text.parseError)
        val missing = GltfFactsReader.read(File(tmp.root, "absent.gltf"))
        assertEquals("File not found", missing.parseError)
        assertEquals(0L, missing.fileSizeBytes)
    }

    @Test
    fun `images from external files, external buffers and data uris`() {
        write("tex.png", pngHeader(512, 256))
        val buf = ByteArray(8) + pngHeader(64, 32)
        write("buf.bin", buf)
        val dataPng = "data:image/png;base64," + Base64.getEncoder().encodeToString(pngHeader(128, 128))
        val dataBuf = "data:application/octet-stream;base64," + Base64.getEncoder().encodeToString(ByteArray(4) + pngHeader(16, 8))
        val doc = """{"asset":{"version":"2.0"},
            "buffers":[{"uri":"buf.bin","byteLength":${buf.size}},{"uri":"$dataBuf","byteLength":37}],
            "bufferViews":[{"buffer":0,"byteOffset":8,"byteLength":33},{"buffer":0,"byteOffset":4000,"byteLength":33},
                           {"buffer":1,"byteOffset":4,"byteLength":33},{"buffer":1,"byteOffset":400,"byteLength":33},
                           {"buffer":7,"byteLength":33},{"buffer":0,"byteOffset":-1,"byteLength":33}],
            "images":[{"uri":"tex.png"},{"bufferView":0},{"bufferView":1},{"bufferView":2},{"bufferView":3},{"bufferView":4},
                      {"bufferView":5},{"uri":"$dataPng"},{"uri":"data:image/png,notbase64"},{},{"uri":"gone.png"}]}"""
        val f = GltfFactsReader.read(write("imgs.gltf", doc))
        assertNull(f.parseError)
        assertEquals(11, f.textureCount)
        assertEquals(512, f.maxTextureSidePx)
        // Each image is estimated as RGBA (4 bytes per pixel) plus a third for mipmaps, per image.
        val expected = listOf(512L * 256, 64L * 32, 16L * 8, 128L * 128).sumOf { it * 4L * 4L / 3L }
        assertEquals(expected, f.estimatedTextureBytes)
        assertEquals(listOf("gone.png"), f.missingResources)
    }

    @Test
    fun `images whose size cannot be read leave the totals unknown`() {
        val doc = """{"asset":{"version":"2.0"},"images":[{"uri":"data:image/png;base64,"},{"uri":"data:image/png;base64,AAAA"}]}"""
        val f = GltfFactsReader.read(write("unknown.gltf", doc))
        assertEquals(2, f.textureCount)
        assertNull(f.maxTextureSidePx)
        assertNull(f.estimatedTextureBytes)
    }
}
