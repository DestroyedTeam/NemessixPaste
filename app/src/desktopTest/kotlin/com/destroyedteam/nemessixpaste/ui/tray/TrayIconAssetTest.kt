package com.destroyedteam.nemessixpaste.ui.tray

import com.destroyedteam.nemessixpaste.app.generated.resources.Res
import kotlinx.coroutines.runBlocking
import org.jetbrains.skia.Data
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Surface
import org.jetbrains.skia.svg.SVGDOM
import java.awt.image.BufferedImage
import java.io.File
import java.security.MessageDigest
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Asset/raster regression only: no app bootstrap, real clipboard or input permissions. */
class TrayIconAssetTest {
    @Test
    fun `packaged tray assets match the selected B artwork`() =
        runBlocking {
            assertEquals(
                "f82a15bc6db44c1d6a3215d4724f8d85c86117bce33432d62228d73d123ab167",
                sha256(Res.readBytes("drawable/nemessixpaste_tray.svg")),
            )
            assertEquals(
                "244d1eaa7731931c5e20f23782691d4e962210c7f953007f35e3effac42ed7c4",
                sha256(resource("branding/tray/tile-n-template.svg")),
            )
            assertEquals(
                "5effacbf1fb8e12230f90bb76a406370620b57e0a5fb57a5800124b951fda175",
                sha256(resource("nemessixpaste-mac-tray.png")),
            )
        }

    @Test
    fun `SVG renderer preserves blue body and transparent N at tray sizes`() =
        runBlocking {
            val svg = Res.readBytes("drawable/nemessixpaste_tray.svg")
            for (size in listOf(16, 20, 22, 24, 32, 40)) {
                val png = render(svg, size)
                export("tile-n-blue-$size.png", png)
                assertSilhouette(assertNotNull(ImageIO.read(png.inputStream())), size, 0x0A84FF)
            }
        }

    @Test
    fun `macOS uses a black alpha template with the same transparent N`() {
        val template = resource("nemessixpaste-mac-tray.png")
        assertSilhouette(assertNotNull(ImageIO.read(template.inputStream())), 40, 0x000000)
        val png = render(resource("branding/tray/tile-n-template.svg"), 40)
        export("tile-n-template-40.png", png)
        assertSilhouette(assertNotNull(ImageIO.read(png.inputStream())), 40, 0x000000)
    }

    private fun assertSilhouette(
        image: BufferedImage,
        size: Int,
        color: Int,
    ) {
        assertEquals(size, image.width)
        assertEquals(size, image.height)
        assertEquals(0, image.getRGB(0, 0) ushr 24, "Outside the rounded tile must be transparent")
        assertEquals(0, image.getRGB(size / 2, size / 2) ushr 24, "The N must be a transparent cutout")
        var opaque = 0
        var transparentCoverage = 0
        for (y in 0 until size) {
            for (x in 0 until size) {
                val pixel = image.getRGB(x, y)
                val alpha = pixel ushr 24
                // At 16 px most cutout edges are antialiased. Count their actual
                // alpha coverage instead of treating them as completely opaque.
                transparentCoverage += 255 - alpha
                if (alpha == 255) {
                    opaque++
                    assertEquals(color, pixel and 0xFFFFFF, "Unexpected opaque color at $x,$y in ${size}px icon")
                }
            }
        }
        assertTrue(opaque > size * size / 4, "The renderer must produce a visible tile, not an empty mask")
        assertTrue(
            transparentCoverage > size * size * 255 / 5,
            "The transparent N and exterior must survive rasterization",
        )
    }

    private fun render(
        svg: ByteArray,
        size: Int,
    ): ByteArray =
        Data.makeFromBytes(svg).use { data ->
            SVGDOM(data).use { dom ->
                Surface.makeRasterN32Premul(size, size).use { surface ->
                    surface.canvas.clear(0)
                    surface.canvas.scale(size / 20f, size / 20f)
                    dom.setContainerSize(20f, 20f)
                    dom.render(surface.canvas)
                    surface.makeImageSnapshot().use { image ->
                        assertNotNull(image.encodeToData(EncodedImageFormat.PNG)).use { it.bytes }
                    }
                }
            }
        }

    private fun resource(path: String): ByteArray =
        assertNotNull(javaClass.classLoader.getResourceAsStream(path), "Missing packaged resource: $path")
            .use { it.readBytes() }

    private fun export(
        name: String,
        png: ByteArray,
    ) {
        val directory = File("build/reports/tray-icon").apply { mkdirs() }
        File(directory, name).writeBytes(png)
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
