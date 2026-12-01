package com.destroyedteam.nemessixpaste.ui.tray

import com.destroyedteam.nemessixpaste.app.generated.resources.Res
import kotlinx.coroutines.runBlocking
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Container/asset checks only; not a claim of macOS or Linux runtime acceptance. */
class ApplicationIconAssetTest {
    @Test
    fun `window and About PNG use the same transparent Tile N`() =
        runBlocking {
            assertTileN(Res.readBytes("drawable/application_icon.png"), 1024)
            assertTileN(Res.readBytes("drawable/nemessixpaste.png"), 1024)
            assertTileN(Res.readBytes("drawable/nemessixpaste_mac.png"), 1024)
            assertEquals(
                Res.readBytes("drawable/nemessixpaste_tray.svg").decodeToString(),
                Res.readBytes("drawable/nemessixpaste_svg.svg").decodeToString(),
            )
        }

    @Test
    fun `Windows ICO contains every supported size and no default launcher artwork`() {
        val bytes = resource("branding/NemessixPaste.ico")
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(0, buffer.short.toInt())
        assertEquals(1, buffer.short.toInt())
        val sizes = listOf(16, 24, 32, 48, 64, 128, 256)
        assertEquals(sizes.size, buffer.short.toInt())
        for (size in sizes) {
            assertEquals(size % 256, buffer.get().toInt() and 255)
            assertEquals(size % 256, buffer.get().toInt() and 255)
            buffer.short
            assertEquals(1, buffer.short.toInt())
            assertEquals(32, buffer.short.toInt())
            val length = buffer.int
            val offset = buffer.int
            assertTrue(offset >= 6 + sizes.size * 16 && offset + length <= bytes.size)
            assertTileN(bytes.copyOfRange(offset, offset + length), size)
        }
    }

    @Test
    fun `macOS ICNS retains full size and Retina Tile N exports`() {
        val bytes = resource("branding/NemessixPaste.icns")
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
        assertEquals("icns", bytes.copyOfRange(0, 4).decodeToString())
        buffer.position(4)
        assertEquals(bytes.size, buffer.int)
        val sizes =
            mapOf(
                "icp4" to 16,
                "icp5" to 32,
                "icp6" to 64,
                "ic07" to 128,
                "ic08" to 256,
                "ic09" to 512,
                "ic10" to 1024,
                "ic11" to 32,
                "ic12" to 64,
                "ic13" to 256,
                "ic14" to 512,
            )
        val seen = mutableSetOf<String>()
        while (buffer.hasRemaining()) {
            val type = ByteArray(4).also { buffer.get(it) }.decodeToString()
            val length = buffer.int
            assertTrue(length >= 8 && length - 8 <= buffer.remaining())
            val png = ByteArray(length - 8).also { buffer.get(it) }
            assertTileN(png, assertNotNull(sizes[type]))
            assertTrue(seen.add(type))
        }
        assertEquals(sizes.keys, seen)
    }

    private fun assertTileN(
        bytes: ByteArray,
        size: Int,
    ) {
        val image = assertNotNull(ImageIO.read(bytes.inputStream()))
        assertEquals(size, image.width)
        assertEquals(size, image.height)
        assertEquals(0, image.getRGB(0, 0) ushr 24)
        assertEquals(0, image.getRGB(size / 2, size / 2) ushr 24, "N must remain transparent")
        var opaque = 0
        for (y in 0 until size) {
            for (x in 0 until size) {
                val pixel = image.getRGB(x, y)
                if (pixel ushr 24 == 255) {
                    assertEquals(0x0A84FF, pixel and 0xFFFFFF)
                    opaque++
                }
            }
        }
        assertTrue(opaque > size * size / 4)
    }

    private fun resource(path: String): ByteArray =
        assertNotNull(javaClass.classLoader.getResourceAsStream(path)).use { it.readBytes() }
}
