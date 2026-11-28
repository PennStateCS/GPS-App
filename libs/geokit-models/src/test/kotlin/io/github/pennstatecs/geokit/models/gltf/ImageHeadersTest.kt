package io.github.pennstatecs.geokit.models.gltf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Image size sniffing, with headers built from the format specifications (PNG IHDR, JPEG SOFn markers,
 * WebP VP8/VP8L/VP8X, KTX2 header), independent of any image library.
 */
class ImageHeadersTest {

    private fun b(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

    private fun png(w: Int, h: Int): ByteArray {
        val bb = ByteBuffer.allocate(33).order(ByteOrder.BIG_ENDIAN)
        bb.put(b(0x89, 'P'.code, 'N'.code, 'G'.code, 0x0D, 0x0A, 0x1A, 0x0A))
        bb.putInt(13); bb.put("IHDR".toByteArray()); bb.putInt(w); bb.putInt(h)
        return bb.array()
    }

    private fun sof(marker: Int, w: Int, h: Int) =
        b(0xFF, marker, 0, 17, 8, h shr 8, h and 0xFF, w shr 8, w and 0xFF, 3) + ByteArray(9)

    private fun riff(chunk: String, payload: ByteArray): ByteArray {
        val body = "WEBP".toByteArray() + chunk.toByteArray() + le32(payload.size) + payload
        return "RIFF".toByteArray() + le32(body.size) + body
    }

    private fun le32(n: Int) = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(n).array()
    private fun le24(n: Int) = b(n and 0xFF, (n shr 8) and 0xFF, (n shr 16) and 0xFF)

    @Test
    fun `PNG IHDR width and height`() {
        assertEquals(640 to 480, ImageHeaders.dimensions(png(640, 480)))
        assertNull(ImageHeaders.dimensions(png(0, 480)))
        assertNull(ImageHeaders.dimensions(png(640, 480).copyOf(23)))
        val notIhdr = png(640, 480).also { it[12] = 'X'.code.toByte() }
        assertNull(ImageHeaders.dimensions(notIhdr))
    }

    @Test
    fun `JPEG skips segments, fill bytes and restart markers to the SOF`() {
        val app0 = b(0xFF, 0xE0, 0, 16) + "JFIF".toByteArray() + ByteArray(10)
        val dht = b(0xFF, 0xC4, 0, 4, 0, 0)          // C4 is DHT, not a frame header
        val bytes = b(0xFF, 0xD8) + app0 + b(0x00, 0xFF, 0xFF) + b(0xFF, 0xD0) + b(0xFF, 0x01) + dht + sof(0xC2, 1024, 768)
        assertEquals(1024 to 768, ImageHeaders.dimensions(bytes))
        // Every SOFn except C4/C8/CC is a frame header.
        for (m in listOf(0xC0, 0xC1, 0xC3, 0xC5, 0xCF)) assertEquals(m.toString(16), 5 to 7, ImageHeaders.dimensions(b(0xFF, 0xD8) + sof(m, 5, 7)))
        val jpgDac = b(0xFF, 0xC8, 0, 4, 0, 0) + b(0xFF, 0xCC, 0, 4, 0, 0) + sof(0xC0, 9, 3)
        assertEquals(9 to 3, ImageHeaders.dimensions(b(0xFF, 0xD8) + jpgDac))
    }

    @Test
    fun `JPEG without a readable frame header`() {
        assertNull(ImageHeaders.dimensions(b(0xFF, 0xD8, 0xFF, 0xDA, 0, 8, 0, 0)))       // scan before frame
        assertNull(ImageHeaders.dimensions(b(0xFF, 0xD8, 0xFF, 0xE1, 0, 1, 0, 0)))       // length < 2
        assertNull(ImageHeaders.dimensions(b(0xFF, 0xD8, 0xFF, 0xC0, 0, 17, 8, 0)))      // truncated SOF
        assertNull(ImageHeaders.dimensions(b(0xFF, 0xD8) + sof(0xC0, 0, 7)))           // zero width
        assertNull(ImageHeaders.dimensions(b(0xFF, 0xD8, 0x00)))                        // too short
        assertNull(ImageHeaders.dimensions(b(0xFF, 0xD8, 0xFF, 0xE0, 0, 40, 0, 0, 0, 0)))  // segment runs past the end
    }

    @Test
    fun `WebP lossy, lossless and extended headers`() {
        // VP8: frame tag (3 bytes), start code 9D 01 2A, then 14-bit width and height (upper 2 bits = scale).
        val vp8 = b(0, 0, 0, 0x9D, 0x01, 0x2A) + b(0x20, 0x43, 0xF0, 0x80)   // 800 | scale bits, 240 | scale bits
        assertEquals(800 to 240, ImageHeaders.dimensions(riff("VP8 ", vp8 + ByteArray(4))))
        // VP8L: signature 0x2F, then 14 bits width-1, 14 bits height-1.
        val bits = (300 - 1) or ((200 - 1) shl 14)
        assertEquals(300 to 200, ImageHeaders.dimensions(riff("VP8L", b(0x2F) + le32(bits) + ByteArray(5))))
        // VP8X: flags (4 bytes), canvas width-1 and height-1 as 24-bit little endian.
        assertEquals(5000 to 3000, ImageHeaders.dimensions(riff("VP8X", ByteArray(4) + le24(4999) + le24(2999))))
        assertNull(ImageHeaders.dimensions(riff("ALPH", ByteArray(10))))
        assertNull(ImageHeaders.dimensions(riff("VP8X", ByteArray(4) + le24(4999)).copyOf(29)))
    }

    @Test
    fun `KTX2 pixel size, 1D textures have height 1`() {
        val id = b(0xAB, 'K'.code, 'T'.code, 'X'.code, ' '.code, '2'.code, '0'.code, 0xBB, 0x0D, 0x0A, 0x1A, 0x0A)
        val header = id + le32(37) + le32(0) + le32(2048) + le32(1024)
        assertEquals(2048 to 1024, ImageHeaders.dimensions(header))
        val oneD = id + le32(37) + le32(0) + le32(256) + le32(0)
        assertEquals(256 to 1, ImageHeaders.dimensions(oneD))
        assertNull(ImageHeaders.dimensions(id + le32(37) + le32(0) + le32(0) + le32(4)))
        assertNull(ImageHeaders.dimensions(header.copyOf(27)))
    }

    @Test
    fun `unknown or empty data has no size`() {
        assertNull(ImageHeaders.dimensions(ByteArray(0)))
        assertNull(ImageHeaders.dimensions("GIF89a........................".toByteArray()))
    }
}
