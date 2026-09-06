package com.destroyedteam.nemessixpaste.paste.plugin.type

import com.destroyedteam.nemessixpaste.app.AppInfo
import com.destroyedteam.nemessixpaste.db.paste.PasteDao
import com.destroyedteam.nemessixpaste.paste.DesktopReadTransferable
import com.destroyedteam.nemessixpaste.paste.DesktopTransferableProducer
import com.destroyedteam.nemessixpaste.paste.PasteCollector
import com.destroyedteam.nemessixpaste.paste.PasteReleaseService
import com.destroyedteam.nemessixpaste.paste.PasteSourceContext
import com.destroyedteam.nemessixpaste.paste.item.HtmlPasteItem
import com.destroyedteam.nemessixpaste.paste.item.PasteItem
import com.destroyedteam.nemessixpaste.paste.toPasteDataFlavor
import com.destroyedteam.nemessixpaste.platform.Platform
import com.destroyedteam.nemessixpaste.platform.windows.html.HTMLCodec
import com.destroyedteam.nemessixpaste.utils.getJsonUtils
import io.mockk.coVerify
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.test.runTest
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.Transferable
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull

class DesktopHtmlTypePluginFidelityTest {

    private companion object {

        const val HTML_SENTINEL =
            " \r\n<html>\r\n\t<head><title>  fidelity  </title></head>\r\n" +
                "\t<body><pre>\tfun main() {\r\n\t\tprintln(&quot;a  b&quot;)\r\n\t}\r\n\r\n" +
                "tail  \u00A0 &nbsp;</pre></body>\r\n</html>\r\n\t "
    }

    @Suppress("unused")
    private val jsonUtils = getJsonUtils()

    private val appInfo =
        AppInfo(
            appInstanceId = "html-fidelity-test",
            appVersion = "1.0.0",
            appRevision = "test",
            userName = "testUser",
        )

    @Test
    fun `mac html capture storage and paste-back preserve payload exactly`() =
        runTest {
            val plugin = DesktopHtmlTypePlugin(platform(Platform.MACOS))

            val captured = captureHtml(plugin, HTML_SENTINEL)
            val restored = assertIs<HtmlPasteItem>(PasteItem.fromStoredJson(captured.toStoredJson()))

            assertEquals(HTML_SENTINEL, captured.html)
            assertEquals(HTML_SENTINEL, restored.html)
            assertEquals(captured.hash, restored.hash)
            assertEquals(captured.size, restored.size)
            assertEquals(HTML_SENTINEL, produceHtml(plugin, restored))
        }

    @Test
    fun `windows CF HTML envelope capture and paste-back preserve inner payload exactly`() =
        runTest {
            val plugin = DesktopHtmlTypePlugin(platform(Platform.WINDOWS))
            val cfHtml = String(HTMLCodec.convertToHTMLFormat(HTML_SENTINEL), Charsets.UTF_8)

            val captured = captureHtml(plugin, cfHtml)
            val restored = assertIs<HtmlPasteItem>(PasteItem.fromStoredJson(captured.toStoredJson()))
            val pasteBackEnvelope = produceHtml(plugin, restored)

            assertEquals(HTML_SENTINEL, captured.html)
            assertEquals(HTML_SENTINEL, restored.html)
            assertEquals(HTML_SENTINEL, decodeCfHtmlDocument(pasteBackEnvelope))
        }

    @Test
    fun `legacy incomplete CF HTML header strips only envelope and terminal nul`() =
        runTest {
            val plugin = DesktopHtmlTypePlugin(platform(Platform.WINDOWS))
            val incompleteEnvelope = "Version:1.0\r\nStartHTML:-1\r\nEndHTML:-1\r\n$HTML_SENTINEL\u0000"

            val captured = captureHtml(plugin, incompleteEnvelope)

            assertEquals(HTML_SENTINEL.substring(HTML_SENTINEL.indexOf('<')), captured.html)
        }

    private suspend fun captureHtml(
        plugin: DesktopHtmlTypePlugin,
        html: String,
    ): HtmlPasteItem {
        val pasteDao: PasteDao = mockk(relaxed = true)
        val pasteReleaseService: PasteReleaseService = mockk(relaxed = true)
        val pasteTransferable = DesktopReadTransferable(RawHtmlTransferable(html))
        val collector =
            PasteCollector(
                itemCount = 1,
                appInfo = appInfo,
                pasteDao = pasteDao,
                pasteReleaseService = pasteReleaseService,
                sourceContext = PasteSourceContext(source = null, remote = false),
            )
        val flavor = DataFlavor.selectionHtmlFlavor.toPasteDataFlavor()

        plugin.createPrePasteItem(
            itemIndex = 0,
            identifier = DesktopHtmlTypePlugin.HTML_ID,
            pasteTransferable = pasteTransferable,
            pasteCollector = collector,
        )
        plugin.loadRepresentation(
            pasteId = 1L,
            itemIndex = 0,
            identity = DesktopHtmlTypePlugin.HTML_ID,
            dataFlavor = flavor,
            dataFlavorMap = mapOf(DesktopHtmlTypePlugin.HTML_ID to listOf(flavor)),
            pasteTransferable = pasteTransferable,
            pasteCollector = collector,
        )
        collector.completeCollect(1L)

        val capturedItems = slot<List<PasteItem>>()
        coVerify {
            pasteReleaseService.releaseLocalPasteData(
                id = 1L,
                pasteItems = capture(capturedItems),
                targetAppInstanceIds = null,
            )
        }
        return assertIs(capturedItems.captured.single())
    }

    private suspend fun produceHtml(
        plugin: DesktopHtmlTypePlugin,
        pasteItem: HtmlPasteItem,
    ): String {
        val transferable =
            assertNotNull(
                DesktopTransferableProducer(listOf(plugin)).produce(
                    pasteItem = pasteItem,
                    localOnly = false,
                ),
            )
        return assertIs<String>(transferable.getTransferData(DataFlavor.selectionHtmlFlavor))
    }

    private fun decodeCfHtmlDocument(envelope: String): String {
        val bytes = envelope.encodeToByteArray()
        val start = readOffset(envelope, "StartHTML")
        val end = readOffset(envelope, "EndHTML")
        return bytes.copyOfRange(start, end).toString(Charsets.UTF_8)
    }

    private fun readOffset(
        envelope: String,
        field: String,
    ): Int =
        requireNotNull(
            envelope
                .lineSequence()
                .firstOrNull { it.startsWith("$field:") }
                ?.substringAfter(':')
                ?.trim()
                ?.toIntOrNull(),
        )

    private fun platform(name: String): Platform =
        Platform(
            name = name,
            arch = "test",
            bitMode = 64,
            version = "test",
        )
}

private class RawHtmlTransferable(
    private val html: String,
) : Transferable {

    override fun getTransferDataFlavors(): Array<DataFlavor> = arrayOf(DataFlavor.selectionHtmlFlavor)

    override fun isDataFlavorSupported(flavor: DataFlavor?): Boolean = flavor == DataFlavor.selectionHtmlFlavor

    override fun getTransferData(flavor: DataFlavor?): Any {
        require(isDataFlavorSupported(flavor)) { "Unsupported flavor: $flavor" }
        return html
    }
}
