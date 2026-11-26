package com.destroyedteam.nemessixpaste.paste

import com.destroyedteam.nemessixpaste.config.DesktopAppConfig
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createHtmlPasteItem
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createRtfPasteItem
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createTextPasteItem
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createUrlPasteItem
import com.destroyedteam.nemessixpaste.paste.plugin.type.DesktopHtmlTypePlugin
import com.destroyedteam.nemessixpaste.paste.plugin.type.DesktopRtfTypePlugin
import com.destroyedteam.nemessixpaste.paste.plugin.type.DesktopTextTypePlugin
import com.destroyedteam.nemessixpaste.paste.plugin.type.DesktopUrlTypePlugin
import com.destroyedteam.nemessixpaste.platform.Platform
import com.destroyedteam.nemessixpaste.utils.getJsonUtils
import kotlinx.coroutines.test.runTest
import java.awt.datatransfer.DataFlavor
import java.io.InputStream
import java.io.Reader
import java.io.StringReader
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class ClipboardReliabilityRegressionTest {
    @Suppress("unused")
    private val json = getJsonUtils()

    @Test
    fun `URL-only records also publish exact plain text on all desktops`() =
        runTest {
            val original = "https://example.invalid/a%2Fb?q=one%20two&literal=&amp;#part"
            for (os in listOf(Platform.MACOS, Platform.WINDOWS, Platform.LINUX)) {
                val platform = Platform(os, "test", 64, "test")
                val producer = DesktopTransferableProducer(listOf(DesktopUrlTypePlugin(platform)))
                val transfer = assertNotNull(producer.produce(createUrlPasteItem(url = original), false))
                assertTrue(transfer.isDataFlavorSupported(DataFlavor.stringFlavor), os)
                assertEquals(original, transfer.getTransferData(DataFlavor.stringFlavor))
            }
        }

    @Test
    fun `HTML-only records preserve rich markup and offer readable plain text`() =
        runTest {
            val html = "<pre>    code\tA\n\ntrailing  &nbsp;&amp;nbsp; &lt;tag&gt; 中文</pre>"
            val platform = Platform(Platform.MACOS, "test", 64, "test")
            val producer = DesktopTransferableProducer(listOf(DesktopHtmlTypePlugin(platform)))
            val transfer = assertNotNull(producer.produce(createHtmlPasteItem(html = html), false))
            assertTrue(transfer.isDataFlavorSupported(DataFlavor.stringFlavor))
            assertEquals(
                "    code\tA\n\ntrailing  \u00a0&nbsp; <tag> 中文",
                transfer.getTransferData(DataFlavor.stringFlavor),
            )
            assertEquals(html, transfer.getTransferData(DataFlavor.selectionHtmlFlavor))
        }

    @Test
    fun `native RTF bytes can be read again after a consumer probe`() =
        runTest {
            val original = "{\\rtf1\\ansi hello\\par }"
            val producer = DesktopTransferableProducer(listOf(DesktopRtfTypePlugin()))
            val transfer = assertNotNull(producer.produce(createRtfPasteItem(rtf = original), false))
            repeat(3) {
                val bytes =
                    assertIs<InputStream>(
                        transfer.getTransferData(DesktopRtfTypePlugin.RTF_DATA_FLAVOR),
                    ).use { it.readBytes() }
                assertContentEquals(original.encodeToByteArray(), bytes)
            }
        }

    @Test
    fun `RTF-only records also offer plain text without replacing original bytes`() =
        runTest {
            val original = "{\\rtf1\\ansi hello\\par }"
            val producer = DesktopTransferableProducer(listOf(DesktopRtfTypePlugin()))
            val transfer = assertNotNull(producer.produce(createRtfPasteItem(rtf = original), false))
            assertTrue(transfer.isDataFlavorSupported(DataFlavor.stringFlavor))
            assertTrue(transfer.getTransferData(DataFlavor.stringFlavor).toString().contains("hello"))
        }

    @Test
    fun `URI and binary streams are repeatable for independent consumers`() {
        val flavor = DataFlavor("text/uri-list;class=java.io.InputStream")
        val original = "file:///tmp/a%20b.png\r\n".encodeToByteArray()
        val transfer = DesktopWriteTransferableBuilder().add(flavor.toPasteDataFlavor(), original.inputStream()).build()
        repeat(3) {
            assertContentEquals(
                original,
                assertIs<InputStream>(transfer.getTransferData(flavor)).use { it.readBytes() },
            )
        }
    }

    @Test
    fun `reader flavors are repeatable without normalizing whitespace`() {
        val flavor = DataFlavor("text/plain;class=java.io.Reader")
        val original = "  \tcode\r\n\r\n\u00a0tail  "
        val transfer = DesktopWriteTransferableBuilder().add(flavor.toPasteDataFlavor(), StringReader(original)).build()
        repeat(3) {
            assertEquals(original, assertIs<Reader>(transfer.getTransferData(flavor)).use { it.readText() })
        }
    }

    @Test
    fun `advertised flavors cannot be mutated by a clipboard consumer`() {
        val transfer =
            DesktopWriteTransferableBuilder()
                .add(
                    DataFlavor.stringFlavor.toPasteDataFlavor(),
                    "original",
                ).build()
        transfer.transferDataFlavors[0] = DataFlavor.imageFlavor
        assertContentEquals(arrayOf(DataFlavor.stringFlavor), transfer.transferDataFlavors)
    }

    @Test
    fun `derived fallbacks do not overwrite an explicit original text representation`() =
        runTest {
            val exact = " \r\n\t<code>  a & b\r\n\u00a0tail  "
            val platform = Platform(Platform.MACOS, "test", 64, "test")
            val transfer =
                DesktopWriteTransferableBuilder()
                    .add(DesktopTextTypePlugin(), createTextPasteItem(text = exact), false)
                    .add(DesktopUrlTypePlugin(platform), createUrlPasteItem(url = "https://example.invalid/"), false)
                    .add(DesktopHtmlTypePlugin(platform), createHtmlPasteItem(html = "<b>different</b>"), false)
                    .build()
            assertEquals(exact, transfer.getTransferData(DataFlavor.stringFlavor))
        }

    @Test
    fun `new desktop profiles preserve mixed formats by default but explicit preferences remain`() {
        assertFalse(DesktopAppConfig(language = "en").pastePrimaryTypeOnly)
        assertTrue(DesktopAppConfig(language = "en", pastePrimaryTypeOnly = true).pastePrimaryTypeOnly)
    }
}
