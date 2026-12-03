package com.destroyedteam.nemessixpaste.platform.windows

import com.destroyedteam.nemessixpaste.core.nativecore.CompositeBlock
import com.destroyedteam.nemessixpaste.core.nativecore.CompositeDocument
import com.destroyedteam.nemessixpaste.core.nativecore.ImRichDocument
import com.destroyedteam.nemessixpaste.core.nativecore.ImRichElement
import com.destroyedteam.nemessixpaste.core.nativecore.ImXmlDialect
import com.destroyedteam.nemessixpaste.core.nativecore.NemessixCoreBridge
import com.destroyedteam.nemessixpaste.paste.DesktopWriteTransferable
import com.destroyedteam.nemessixpaste.paste.LocalOnlyFlavor
import com.destroyedteam.nemessixpaste.paste.MacosNativeTransferable
import com.destroyedteam.nemessixpaste.paste.PasteCollection
import com.destroyedteam.nemessixpaste.paste.PasteData
import com.destroyedteam.nemessixpaste.paste.PasteType
import com.destroyedteam.nemessixpaste.paste.composite.CompositeClipboardService
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createFilesPasteItem
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createHtmlPasteItem
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createImagesPasteItem
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createTextPasteItem
import com.destroyedteam.nemessixpaste.path.UserDataPathProvider
import com.destroyedteam.nemessixpaste.presist.SingleFileInfoTree
import io.mockk.every
import io.mockk.mockk
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okio.Path
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.Transferable
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.io.Reader
import java.nio.file.Files
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WindowsImAndTargetProfileBridgeTest {

    private val tinyPng: ByteArray =
        Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==",
        )

    private val json = Json { encodeDefaults = true }

    @Test
    fun `WeChat and QQ RichEdit XML capture delegates to NemessixCoreBridge and rejects UNC paths`() {
        assertTrue(NemessixCoreBridge.isAvailable, "nemessix_core must be loaded in desktopTest")

        val weChatXml =
            NemessixCoreBridge
                .emitImRichEditXml(
                    ImRichDocument(
                        dialect = ImXmlDialect.WE_CHAT,
                        elements =
                            listOf(
                                ImRichElement.Text("混排发图 🚀"),
                                ImRichElement.Image("C:\\Users\\demo\\Pictures\\shot 1.png"),
                                ImRichElement.Image("\\\\evil-server\\share\\ntlm.png"),
                            ),
                    ),
                ).getOrThrow()
        val weChatPayload = buildImRichEditClipboardPayload(ImXmlDialect.WE_CHAT, weChatXml)
        assertEquals(ClipboardFormats.WECHAT_RICHEDIT_FORMAT_NAME, weChatPayload.formatName)
        assertEquals(0.toByte(), weChatPayload.bytes.last())

        val delegate = MapTransferable(mapOf(DataFlavor.stringFlavor to "???? corrupted CF_TEXT"))
        val raw =
            WindowsClipboardRawFormats(
                unicodeText = "混排发图 🚀",
                cfHtml = null,
                pngBytes = null,
                imRichEditBytes = weChatPayload.bytes,
                imRichEditDialect = ImXmlDialect.WE_CHAT,
            )
        val transferable = WindowsFidelityTransferable(delegate, raw)

        assertTrue(transferable.isDataFlavorSupported(windowsImRichEditFlavor))
        assertTrue(transferable.isDataFlavorSupported(DataFlavor.selectionHtmlFlavor))
        val html = assertIs<String>(transferable.getTransferData(DataFlavor.selectionHtmlFlavor))
        assertTrue(html.startsWith("Version:1.0"), "Synthesized IM HTML must carry CF_HTML envelope")
        assertTrue(html.contains("StartHTML:") && html.contains("StartFragment:"))
        assertTrue(html.contains("file:///C:/Users/demo/Pictures/shot%201.png"))
        assertFalse(html.contains("evil-server"), "UNC path must never be emitted into local file URI")
        assertEquals("混排发图 🚀", transferable.getTransferData(DataFlavor.stringFlavor))

        // QQ Unicode RichEdit uses UTF-16LE + two-byte NUL and round-trips through NemessixCoreBridge.
        val qqXml =
            NemessixCoreBridge
                .emitImRichEditXml(
                    ImRichDocument(
                        dialect = ImXmlDialect.QQ,
                        elements =
                            listOf(
                                ImRichElement.Text("QQ图文"),
                                ImRichElement.Image("C:\\Temp\\qq_img.png"),
                            ),
                    ),
                ).getOrThrow()
        val qqPayload = buildImRichEditClipboardPayload(ImXmlDialect.QQ, qqXml)
        assertEquals(ClipboardFormats.QQ_UNICODE_RICHEDIT_FORMAT_NAME, qqPayload.formatName)
        assertContentEquals(byteArrayOf(0, 0), qqPayload.bytes.takeLast(2).toByteArray())
        val parsedQq = NemessixCoreBridge.parseImRichEdit(qqPayload.bytes).getOrThrow()
        assertEquals(ImXmlDialect.QQ, parsedQq.dialect)
        assertEquals(2, parsedQq.elements.size)
        assertEquals(ImRichElement.Image("C:\\Temp\\qq_img.png"), parsedQq.elements[1])
    }

    @Test
    fun `CF_UNICODETEXT overrides corrupted CF_TEXT across String, Reader, and InputStream flavors`() {
        val readerFlavor = DataFlavor("text/plain; class=java.io.Reader; charset=UTF-8", "Reader text")
        val streamFlavor = DataFlavor("text/plain; class=java.io.InputStream; charset=UTF-8", "Stream text")
        val delegate =
            MapTransferable(
                mapOf(
                    DataFlavor.stringFlavor to "???? Edge CF_TEXT",
                    readerFlavor to "???? Reader CF_TEXT".reader(),
                    streamFlavor to "???? Stream CF_TEXT".byteInputStream(),
                ),
            )
        val expected = "中文混合 DataURI 🚀\r\n第二行"
        val transferable =
            WindowsFidelityTransferable(
                delegate,
                WindowsClipboardRawFormats(unicodeText = expected, cfHtml = null),
            )

        assertEquals(expected, transferable.getTransferData(DataFlavor.stringFlavor))
        val readerOut = assertIs<Reader>(transferable.getTransferData(readerFlavor)).use { it.readText() }
        assertEquals(expected, readerOut)
        val streamOut =
            assertIs<InputStream>(transferable.getTransferData(streamFlavor))
                .use { it.readBytes().toString(Charsets.UTF_8) }
        assertEquals(expected, streamOut)
    }

    @Test
    fun `native write overlay honors P2 bitmap-only, P3 file-batch-only, and P4 inline-HTML without double CF_HTML`() {
        val provider = mockk<UserDataPathProvider>(relaxed = true)
        val imgItem =
            createImagesPasteItem(
                identifiers = listOf("image/png"),
                relativePathList = listOf("shot.png"),
                fileInfoTreeMap = emptyMap(),
            )
        val imgData =
            PasteData(
                id = 10L,
                appInstanceId = "test",
                pasteAppearItem = imgItem,
                pasteCollection = PasteCollection(emptyList()),
                pasteType = PasteType.IMAGE_TYPE.type,
                size = tinyPng.size.toLong(),
                hash = "img-h",
            )

        // P2 (Discord / Edge single image): transferable has bitmap only, NO javaFileListFlavor, NO stringFlavor.
        val p2Transferable =
            DesktopWriteTransferable(
                linkedMapOf(MacosNativeTransferable.PNG_FLAVOR to ByteArrayInputStream(tinyPng)),
            )
        val p2Overlay =
            resolveWindowsNativeWriteOverlayForPasteData(
                pasteData = imgData,
                transferable = p2Transferable,
                targetAppName = "Discord",
                legacySoftwareCompatibility = true,
                userDataPathProvider = provider,
                pngBytesResolver = { tinyPng },
            )
        assertContentEquals(tinyPng, p2Overlay.pngBytes)
        assertNull(p2Overlay.unicodeText)
        assertNull(p2Overlay.ansiText)
        assertNull(p2Overlay.html)
        assertNull(p2Overlay.imRichEdit)

        // P3 (Explorer file batch): transferable has javaFileListFlavor ONLY -> MUST NOT inject PNG/HTML/text!
        val p3Transferable =
            DesktopWriteTransferable(
                linkedMapOf(DataFlavor.javaFileListFlavor to listOf(File("/tmp/shot.png"))),
            )
        val p3Overlay =
            resolveWindowsNativeWriteOverlayForPasteData(
                pasteData = imgData,
                transferable = p3Transferable,
                targetAppName = "explorer.exe",
                legacySoftwareCompatibility = true,
                userDataPathProvider = provider,
                pngBytesResolver = { tinyPng },
            )
        assertNull(p3Overlay.pngBytes, "P3 Explorer file batch must not re-inject native PNG")
        assertNull(p3Overlay.unicodeText)
        assertNull(p3Overlay.html)

        // P4 (Web rich editor with already-enveloped projected CF_HTML): no double Version: header, no PNG!
        val alreadyEnveloped =
            String(
                buildCfHtmlClipboardPayload(
                    "<p>Hello <img src=\"data:image/png;base64,AA==\"/></p>",
                ).dropLast(1).toByteArray(),
                Charsets.UTF_8,
            )
        val p4Transferable =
            DesktopWriteTransferable(
                linkedMapOf(
                    DataFlavor.selectionHtmlFlavor to alreadyEnveloped,
                    DataFlavor.stringFlavor to "Hello",
                ),
            )
        val textData =
            PasteData(
                id = 11L,
                appInstanceId = "test",
                pasteAppearItem = createTextPasteItem(text = "Hello"),
                pasteCollection = PasteCollection(emptyList()),
                pasteType = PasteType.TEXT_TYPE.type,
                size = 5L,
                hash = "txt-h",
            )
        val p4Overlay =
            resolveWindowsNativeWriteOverlayForPasteData(
                pasteData = textData,
                transferable = p4Transferable,
                targetAppName = "msedge.exe",
                legacySoftwareCompatibility = false,
                userDataPathProvider = provider,
                pngBytesResolver = { tinyPng },
            )
        assertEquals("Hello", p4Overlay.unicodeText)
        val p4Html = assertNotNull(p4Overlay.html)
        assertNull(p4Overlay.pngBytes)
        val cfBytes = buildCfHtmlClipboardPayload(p4Html)
        val cfStr = cfBytes.dropLast(1).toByteArray().toString(Charsets.UTF_8)
        assertEquals(1, Regex("Version:", RegexOption.IGNORE_CASE).findAll(cfStr).count())
    }

    @Test
    fun `P6 composite paste targeting Windows WeChat and QQ emits native IM RichEdit XML via NemessixCoreBridge`() {
        assertTrue(NemessixCoreBridge.isAvailable, "nemessix_core must be loaded in desktopTest")
        val tmpDir = Files.createTempDirectory("win-im-p6-test").toFile()
        try {
            val imgFile = File(tmpDir, "chart.png").apply { writeBytes(tinyPng) }
            val compositeDoc =
                CompositeDocument(
                    blocks =
                        listOf(
                            CompositeBlock.Text("请看报表"),
                            CompositeBlock.Image("a1", "chart.png", "image/png", 1, 1),
                        ),
                )
            val htmlItem =
                createHtmlPasteItem(
                    html = "<p>请看报表</p><img src=\"data:image/png;base64,AA==\"/>",
                    extraInfo =
                        buildJsonObject {
                            put(CompositeClipboardService.COMPOSITE_DOCUMENT_V1, json.encodeToString(compositeDoc))
                        },
                )
            val filesItem =
                createFilesPasteItem(
                    basePath = tmpDir.absolutePath,
                    relativePathList = listOf("chart.png"),
                    fileInfoTreeMap =
                        mapOf(
                            "chart.png" to SingleFileInfoTree(size = tinyPng.size.toLong(), hash = "h"),
                        ),
                )
            val compositeData =
                PasteData(
                    id = 20L,
                    appInstanceId = "test",
                    pasteAppearItem = htmlItem,
                    pasteCollection = PasteCollection(listOf(createTextPasteItem(text = "请看报表"), filesItem)),
                    pasteType = PasteType.HTML_TYPE.type,
                    size = 128L,
                    hash = "comp-h",
                )
            val sourceTransferable =
                DesktopWriteTransferable(
                    linkedMapOf(
                        DataFlavor.selectionHtmlFlavor to htmlItem.html,
                        DataFlavor.stringFlavor to "请看报表",
                        DataFlavor.javaFileListFlavor to listOf(imgFile),
                        LocalOnlyFlavor to true,
                    ),
                )
            val provider = mockk<UserDataPathProvider>(relaxed = true)
            every { provider.resolve(any(), any(), any(), any()) } answers {
                firstArg<Path>() / secondArg<String>()
            }

            // Target WeChat -> P6 NATIVE_IM_XML_ATOMIC (WeChat_RichEdit_Format, UTF-8 + NUL)
            val wxOverlay =
                resolveWindowsNativeWriteOverlayForPasteData(
                    pasteData = compositeData,
                    transferable = sourceTransferable,
                    targetAppName = "WeChat.exe",
                    legacySoftwareCompatibility = false,
                    userDataPathProvider = provider,
                    pngBytesResolver = { null },
                )
            assertTrue(wxOverlay.stripNonTextAwtFlavorsForImAtomic)
            assertEquals("请看报表", wxOverlay.unicodeText)
            assertNull(wxOverlay.html)
            assertNull(wxOverlay.pngBytes)
            val wxIm = assertNotNull(wxOverlay.imRichEdit)
            assertEquals(ClipboardFormats.WECHAT_RICHEDIT_FORMAT_NAME, wxIm.formatName)
            assertEquals(ImXmlDialect.WE_CHAT, wxIm.dialect)
            val wxParsed = NemessixCoreBridge.parseImRichEdit(wxIm.bytes).getOrThrow()
            assertEquals(
                listOf(ImRichElement.Text("请看报表"), ImRichElement.Image(imgFile.absolutePath)),
                wxParsed.elements,
            )

            // Stripped AWT transferable preserves string + LocalOnlyFlavor while dropping HTML & CF_HDROP.
            val stripped = buildPlainTextOnlyTransferableForImAtomic(wxOverlay.unicodeText!!, sourceTransferable)
            assertTrue(stripped.isDataFlavorSupported(DataFlavor.stringFlavor))
            assertTrue(stripped.isDataFlavorSupported(LocalOnlyFlavor))
            assertFalse(stripped.isDataFlavorSupported(DataFlavor.javaFileListFlavor))
            assertFalse(stripped.isDataFlavorSupported(DataFlavor.selectionHtmlFlavor))

            // Target QQ -> P6 NATIVE_IM_XML_ATOMIC (QQ_Unicode_RichEdit_Format, UTF-16LE + NUL)
            val qqOverlay =
                resolveWindowsNativeWriteOverlayForPasteData(
                    pasteData = compositeData,
                    transferable = sourceTransferable,
                    targetAppName = "C:\\Program Files (x86)\\Tencent\\QQNT\\QQ.exe",
                    legacySoftwareCompatibility = false,
                    userDataPathProvider = provider,
                    pngBytesResolver = { null },
                )
            val qqIm = assertNotNull(qqOverlay.imRichEdit)
            assertEquals(ClipboardFormats.QQ_UNICODE_RICHEDIT_FORMAT_NAME, qqIm.formatName)
            assertEquals(ImXmlDialect.QQ, qqIm.dialect)
            val qqParsed = NemessixCoreBridge.parseImRichEdit(qqIm.bytes).getOrThrow()
            assertEquals(ImXmlDialect.QQ, qqParsed.dialect)
            assertEquals(
                listOf(ImRichElement.Text("请看报表"), ImRichElement.Image(imgFile.absolutePath)),
                qqParsed.elements,
            )

            // Bare "QQ.exe" process label also routes to QQ native IM XML.
            val bareQqOverlay =
                resolveWindowsNativeWriteOverlayForPasteData(
                    pasteData = compositeData,
                    transferable = sourceTransferable,
                    targetAppName = "QQ.exe",
                    legacySoftwareCompatibility = false,
                    userDataPathProvider = provider,
                    pngBytesResolver = { null },
                )
            assertEquals(ImXmlDialect.QQ, bareQqOverlay.imRichEdit?.dialect)
        } finally {
            tmpDir.deleteRecursively()
        }
    }
}

private class MapTransferable(
    private val map: Map<DataFlavor, Any>,
) : Transferable {
    override fun getTransferDataFlavors(): Array<DataFlavor> = map.keys.toTypedArray()

    override fun isDataFlavorSupported(flavor: DataFlavor?): Boolean = map.containsKey(flavor)

    override fun getTransferData(flavor: DataFlavor?): Any = requireNotNull(map[flavor])
}
