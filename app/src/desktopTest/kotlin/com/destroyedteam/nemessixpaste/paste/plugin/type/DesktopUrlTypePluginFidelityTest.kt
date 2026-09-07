package com.destroyedteam.nemessixpaste.paste.plugin.type

import com.destroyedteam.nemessixpaste.app.AppInfo
import com.destroyedteam.nemessixpaste.paste.DesktopReadTransferable
import com.destroyedteam.nemessixpaste.paste.DesktopTransferableProducer
import com.destroyedteam.nemessixpaste.paste.MacosUrlTransferable
import com.destroyedteam.nemessixpaste.paste.PasteCollector
import com.destroyedteam.nemessixpaste.paste.PasteReleaseService
import com.destroyedteam.nemessixpaste.paste.PasteSourceContext
import com.destroyedteam.nemessixpaste.paste.item.PasteItem
import com.destroyedteam.nemessixpaste.paste.item.UrlPasteItem
import com.destroyedteam.nemessixpaste.paste.toPasteDataFlavor
import com.destroyedteam.nemessixpaste.platform.Platform
import com.destroyedteam.nemessixpaste.utils.getJsonUtils
import io.mockk.coVerify
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.test.runTest
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.StringSelection
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull

class DesktopUrlTypePluginFidelityTest {
    @Suppress("unused")
    private val json = getJsonUtils()

    @Test
    fun `native URL survives real collector storage and all desktop producers`() =
        runTest {
            for (original in listOf(
                "https://example.invalid/pay?q=a%20b&item=1#section",
                "https://example.invalid/?literal=&amp;&numeric=&#38;&encoded=%26amp%3B",
                "https://example.invalid/?a=1&&b=2&trailing=",
                "https://example.invalid/中文?q=你好&other=世界",
            )) {
                val plugin = DesktopUrlTypePlugin(platform(Platform.MACOS))
                val release = mockk<PasteReleaseService>(relaxed = true)
                val collector =
                    PasteCollector(
                        1,
                        AppInfo("url-fidelity", "0.0.1", "test", "test"),
                        mockk(relaxed = true),
                        release,
                        PasteSourceContext(source = null, remote = false),
                    )
                val transfer =
                    DesktopReadTransferable(MacosUrlTransferable(StringSelection("unrelated anchor title"), original))
                val flavor = MacosUrlTransferable.NATIVE_URL.toPasteDataFlavor()
                plugin.createPrePasteItem(0, DesktopUrlTypePlugin.URL, transfer, collector)
                plugin.loadRepresentation(
                    1L,
                    0,
                    DesktopUrlTypePlugin.URL,
                    flavor,
                    mapOf(DesktopUrlTypePlugin.URL to listOf(flavor)),
                    transfer,
                    collector,
                )
                collector.completeCollect(1L)
                val items = slot<List<PasteItem>>()
                coVerify { release.releaseLocalPasteData(1L, capture(items), null) }
                val captured = assertIs<UrlPasteItem>(items.captured.single())
                val stored = assertIs<UrlPasteItem>(PasteItem.fromStoredJson(captured.toStoredJson()))
                assertEquals(original, stored.url)
                assertEquals(captured.hash, stored.hash)
                for (os in listOf(Platform.MACOS, Platform.WINDOWS, Platform.LINUX)) {
                    val producer = DesktopTransferableProducer(listOf(DesktopUrlTypePlugin(platform(os))))
                    val back = assertNotNull(producer.produce(pasteItem = stored, localOnly = false))
                    assertEquals(
                        original,
                        back.getTransferData(DataFlavor("application/x-java-url;class=java.net.URL")).toString(),
                    )
                }
            }
        }

    private fun platform(name: String) = Platform(name, "test", 64, "test")
}
