package com.destroyedteam.nemessixpaste.paste

import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createHtmlPasteItem
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createTextPasteItem
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createUrlPasteItem
import com.destroyedteam.nemessixpaste.paste.plugin.type.DesktopHtmlTypePlugin
import com.destroyedteam.nemessixpaste.paste.plugin.type.DesktopTextTypePlugin
import com.destroyedteam.nemessixpaste.paste.plugin.type.DesktopUrlTypePlugin
import com.destroyedteam.nemessixpaste.platform.Platform
import com.destroyedteam.nemessixpaste.utils.getJsonUtils
import kotlinx.coroutines.test.runTest
import java.awt.datatransfer.DataFlavor
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class PlainTextPasteTransferableTest {
    @Suppress("unused")
    private val jsonUtils = getJsonUtils()

    @Test
    fun `all desktop producers publish only string and local marker for plain text paste`() =
        runTest {
            for (name in listOf(Platform.MACOS, Platform.WINDOWS, Platform.LINUX)) {
                val platform = Platform(name = name, arch = "test", bitMode = 64, version = "test")
                val producer =
                    DesktopTransferableProducer(
                        listOf(
                            DesktopTextTypePlugin(),
                            DesktopHtmlTypePlugin(platform),
                            DesktopUrlTypePlugin(platform),
                        ),
                    )
                val url = "https://example.invalid/a%2Fb?q=one%20two&x=1#fragment"
                val exact = " \r\n\t<code>  a & b\r\n\u00a0tail  "
                for ((item, expected) in listOf(
                    createUrlPasteItem(url = url) to url,
                    createHtmlPasteItem(html = "<p>rich</p>") to exact,
                )) {
                    val data =
                        PasteData(
                            id = 23L,
                            appInstanceId = "transfer-test",
                            pasteAppearItem = item,
                            pasteCollection = PasteCollection(listOf(createTextPasteItem(text = exact))),
                            pasteType = item.getPasteType().type,
                            size = item.size,
                            hash = item.hash,
                            pasteState = PasteState.LOADED,
                        )
                    for (primary in listOf(true, false)) {
                        val transferable =
                            assertNotNull(
                                producer.produce(
                                    assertNotNull(data.asPlainTextPaste()),
                                    localOnly = true,
                                    primary = primary,
                                ),
                            )
                        assertEquals(expected, transferable.getTransferData(DataFlavor.stringFlavor))
                        assertTrue(transferable.transferDataFlavors.contains(DataFlavor.stringFlavor))
                        assertEquals(
                            setOf(DataFlavor.stringFlavor, LocalOnlyFlavor),
                            transferable.transferDataFlavors.toSet(),
                        )
                    }
                }
            }
        }
}
