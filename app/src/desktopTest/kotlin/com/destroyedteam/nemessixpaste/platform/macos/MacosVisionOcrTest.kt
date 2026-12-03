package com.destroyedteam.nemessixpaste.platform.macos

import com.destroyedteam.nemessixpaste.platform.macos.api.MacosApi
import java.awt.Color
import java.awt.Font
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.File
import java.nio.file.Files
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class MacosVisionOcrTest {
    @Test
    fun `native Apple Vision OCR recognizes English and Chinese text from rendered PNG`() {
        if (!System.getProperty("os.name").lowercase().contains("mac")) return

        val tempDir = Files.createTempDirectory("nemessix-vision-ocr").toFile()
        try {
            val imageFile = File(tempDir, "sample.png")
            val image = BufferedImage(900, 260, BufferedImage.TYPE_INT_RGB)
            val g = image.createGraphics()
            try {
                g.color = Color.WHITE
                g.fillRect(0, 0, image.width, image.height)
                g.setRenderingHint(
                    RenderingHints.KEY_TEXT_ANTIALIASING,
                    RenderingHints.VALUE_TEXT_ANTIALIAS_ON,
                )
                g.color = Color.BLACK
                g.font = Font("PingFang SC", Font.BOLD, 48)
                g.drawString("NemessixPaste 2026", 40, 100)
                g.drawString("跨平台剪贴板拆词测试", 40, 190)
            } finally {
                g.dispose()
            }
            ImageIO.write(image, "png", imageFile)

            val recognized = MacosApi.getString(MacosApi.INSTANCE.recognizeTextInImage(imageFile.absolutePath))
            assertNotNull(recognized, "Apple Vision OCR returned null")
            assertTrue(
                recognized.contains("NemessixPaste", ignoreCase = true),
                "Expected English brand token in Vision OCR output, got: $recognized",
            )
            assertTrue(
                recognized.contains("剪贴板") || recognized.contains("跨平台"),
                "Expected Chinese text in Vision OCR output, got: $recognized",
            )
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
