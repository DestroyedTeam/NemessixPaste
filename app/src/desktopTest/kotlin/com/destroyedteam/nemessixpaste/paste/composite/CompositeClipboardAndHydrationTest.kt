package com.destroyedteam.nemessixpaste.paste.composite

import com.destroyedteam.nemessixpaste.app.AppFileType
import com.destroyedteam.nemessixpaste.core.nativecore.CompositeBlock
import com.destroyedteam.nemessixpaste.core.nativecore.NemessixCoreBridge
import com.destroyedteam.nemessixpaste.paste.PasteCollection
import com.destroyedteam.nemessixpaste.paste.PasteData
import com.destroyedteam.nemessixpaste.paste.PasteState
import com.destroyedteam.nemessixpaste.paste.extract.SubItemExtractorService
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createFilesPasteItem
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createImagesPasteItem
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createTextPasteItem
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createUrlPasteItem
import com.destroyedteam.nemessixpaste.paste.item.FilesPasteItem
import com.destroyedteam.nemessixpaste.paste.item.HtmlPasteItem
import com.destroyedteam.nemessixpaste.paste.item.ImagesPasteItem
import com.destroyedteam.nemessixpaste.paste.item.RtfPasteItem
import com.destroyedteam.nemessixpaste.paste.item.TextPasteItem
import com.destroyedteam.nemessixpaste.paste.plugin.type.DesktopHtmlTypePlugin
import com.destroyedteam.nemessixpaste.path.UserDataPathProvider
import com.destroyedteam.nemessixpaste.platform.Platform
import com.destroyedteam.nemessixpaste.presist.SingleFileInfoTree
import com.destroyedteam.nemessixpaste.utils.getCodecsUtils
import io.mockk.every
import io.mockk.mockk
import okio.Path
import okio.Path.Companion.toOkioPath
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.File
import java.nio.file.Files
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CompositeClipboardAndHydrationTest {

    private val codecs = getCodecsUtils()

    private fun createSamplePng(file: File): ByteArray {
        val img = BufferedImage(320, 120, BufferedImage.TYPE_INT_RGB)
        val g = img.createGraphics()
        try {
            g.color = Color(0x2563EB)
            g.fillRect(0, 0, 320, 120)
            g.color = Color.WHITE
            g.fillOval(120, 20, 80, 80)
        } finally {
            g.dispose()
        }
        ImageIO.write(img, "png", file)
        return file.readBytes()
    }

    private fun mockPathProvider(tempRoot: File): UserDataPathProvider {
        val provider = mockk<UserDataPathProvider>(relaxed = true)
        every { provider.resolve(any<String>(), any<AppFileType>()) } answers {
            val name = firstArg<String>()
            val dir = File(tempRoot, "temp").apply { mkdirs() }
            File(dir, name).toOkioPath()
        }
        every { provider.resolve(any<Path>(), any<String>(), any(), any()) } answers {
            firstArg<Path>() / secondArg<String>()
        }
        return provider
    }

    @Test
    fun `merges text, image, link, and file into cross-OS composite clip, sequential steps, and long PNG`() {
        assertTrue(NemessixCoreBridge.isAvailable)
        val root = Files.createTempDirectory("nemessix-composite-test").toFile()
        try {
            val pathProvider = mockPathProvider(root)
            val extractor = SubItemExtractorService(pathProvider)
            val service = CompositeClipboardService(pathProvider, extractor)

            val srcDir = File(root, "src").apply { mkdirs() }
            val pngFile = File(srcDir, "chart.png")
            val pngBytes = createSamplePng(pngFile)
            val pdfFile = File(srcDir, "report.pdf").apply { writeText("%PDF-1.4 demo") }

            val textItem = createTextPasteItem(text = "季度总结：跨平台图文混排与大爆炸拆词已就绪。")
            val imgItem =
                createImagesPasteItem(
                    basePath = srcDir.absolutePath,
                    relativePathList = listOf("chart.png"),
                    fileInfoTreeMap =
                        mapOf(
                            "chart.png" to SingleFileInfoTree(pngBytes.size.toLong(), codecs.hash(pngBytes)),
                        ),
                )
            val urlItem = createUrlPasteItem(url = "https://github.com/DestroyedTeam/NemessixPaste")
            val fileItem =
                createFilesPasteItem(
                    basePath = srcDir.absolutePath,
                    relativePathList = listOf("report.pdf"),
                    fileInfoTreeMap =
                        mapOf(
                            "report.pdf" to SingleFileInfoTree(pdfFile.length(), codecs.hash(pdfFile.readBytes())),
                        ),
                )

            fun wrap(
                id: Long,
                item: com.destroyedteam.nemessixpaste.paste.item.PasteItem,
            ) = PasteData(
                id = id,
                appInstanceId = "dev-mac",
                pasteAppearItem = item,
                pasteCollection = PasteCollection(emptyList()),
                pasteType = item.getPasteType().type,
                size = item.size,
                hash = item.hash,
                pasteState = PasteState.LOADED,
            )

            // 1. Collector basket accumulates sequentially and merges cleanly
            val collector = CompositeCollectorService(service)
            assertFalse(collector.append(wrap(1L, textItem))) // inactive ignores append
            collector.start()
            assertTrue(collector.append(wrap(1L, textItem)))
            assertFalse(collector.append(wrap(1L, textItem))) // dedup by id
            assertTrue(collector.append(wrap(2L, imgItem)))
            assertTrue(collector.append(wrap(3L, urlItem)))
            assertTrue(collector.append(wrap(4L, fileItem)))
            assertEquals(4, collector.state.value.items.size)

            val merged = collector.finishAndMerge("dev-mac").getOrThrow()
            assertFalse(collector.state.value.active)
            assertTrue(
                collector.state.value.items
                    .isEmpty(),
            )

            // 2. Verify canonical CompositeDocument + HTML data:image + RTF + Files collection
            val doc = assertNotNull(service.extractCompositeDocument(merged))
            assertEquals(4, doc.blocks.size)
            assertIs<CompositeBlock.Text>(doc.blocks[0])
            assertIs<CompositeBlock.Image>(doc.blocks[1])
            assertIs<CompositeBlock.Link>(doc.blocks[2])
            assertIs<CompositeBlock.File>(doc.blocks[3])

            val htmlAppear = assertIs<HtmlPasteItem>(merged.pasteAppearItem)
            assertTrue(htmlAppear.html.contains("data:image/png;base64,"))
            assertTrue(merged.pasteCollection.pasteItems.any { it is TextPasteItem })
            assertTrue(merged.pasteCollection.pasteItems.any { it is RtfPasteItem })
            assertTrue(merged.pasteCollection.pasteItems.any { it is FilesPasteItem })

            // 3. Verify P6 sequential multi-step decomposition order
            val steps = service.buildSequentialSteps(merged)
            assertEquals(4, steps.size)
            assertIs<TextPasteItem>(steps[0])
            assertIs<ImagesPasteItem>(steps[1])
            assertIs<TextPasteItem>(steps[2])
            assertIs<FilesPasteItem>(steps[3])

            // 4. Verify Long Image PNG rendering
            val longPng = service.renderCompositeAsLongImage(merged).getOrThrow()
            assertTrue(longPng.isFile && longPng.length() > 1000L)
            val decoded = assertNotNull(ImageIO.read(longPng))
            assertEquals(960, decoded.width)
            assertTrue(decoded.height >= 260)

            // Save a visual proof artifact under build/reports/vnext-ui/
            val reportDir = File("build/reports/vnext-ui").apply { mkdirs() }
            longPng.copyTo(File(reportDir, "composite-long-image.png"), overwrite = true)

            val longImageItem = service.buildLongImagePasteItem(merged).getOrThrow()
            assertEquals(1L, longImageItem.count)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `DesktopHtmlTypePlugin auto-hydrates volatile local file and CF_HTML SourceURL images while rejecting UNC`() {
        assertTrue(NemessixCoreBridge.isAvailable)
        val root = Files.createTempDirectory("nemessix-html-hydrate").toFile()
        try {
            val platform = mockk<Platform>(relaxed = true)
            val plugin = DesktopHtmlTypePlugin(platform)

            val imgFile = File(root, "lo_temp.png")
            createSamplePng(imgFile)

            // 1. LibreOffice-style file:// temp PNG -> hydrated into inline data:image/png;base64,...
            val fileUri = imgFile.toURI().toASCIIString()
            val loHtml = "<p>Writer text</p><img src=\"$fileUri\"/>"
            val hydratedLo = assertNotNull(plugin.hydrateVolatileLocalImages(loHtml))
            assertTrue(hydratedLo.contains("data:image/png;base64,"))
            assertFalse(hydratedLo.contains("file://"))

            // 2. Edge CF_HTML Version:1.0 + SourceURL:file:///... + relative <img src="lo_temp.png">
            val pageUri = File(root, "mixed.html").toURI().toASCIIString()
            val cfEnvelope =
                "Version:1.0\r\nSourceURL:$pageUri\r\n<html><body><p>Edge mixed</p><img src=\"lo_temp.png\"/></body></html>"
            val fragment = "<p>Edge mixed</p><img src=\"lo_temp.png\"/>"
            val hydratedEdge = assertNotNull(plugin.hydrateVolatileLocalImages(fragment, cfEnvelope))
            assertTrue(hydratedEdge.contains("data:image/png;base64,"))

            // 3. UNC network hosts (2-slash, 4-slash Edge/Chromium, backslash) -> rejected (zero SMB/NTLM leak)
            val uncHtml = "<p>Trap</p><img src=\"file://evil-smb-server/share/leak.png\"/>"
            assertNull(plugin.hydrateVolatileLocalImages(uncHtml))
            val uncQuadSlashHtml = "<p>Trap</p><img src=\"file:////evil-smb-server/share/ntlm.png\"/>"
            assertNull(plugin.hydrateVolatileLocalImages(uncQuadSlashHtml))
            val uncBackslashHtml = "<p>Trap</p><img src=\"file:///\\\\evil-smb-server\\share\\ntlm.png\"/>"
            assertNull(plugin.hydrateVolatileLocalImages(uncBackslashHtml))

            // 4. Pure HTML without local files -> returns null (byte-exact untouched)
            assertNull(plugin.hydrateVolatileLocalImages("<p>Hello <b>world</b></p>"))
        } finally {
            root.deleteRecursively()
        }
    }
}
