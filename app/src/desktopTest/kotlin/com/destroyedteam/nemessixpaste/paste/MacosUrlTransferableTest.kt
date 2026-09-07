package com.destroyedteam.nemessixpaste.paste

import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.Transferable
import java.awt.datatransfer.UnsupportedFlavorException
import java.net.URL
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MacosUrlTransferableTest {
    private val awtUrl = DataFlavor("application/x-java-url;class=java.net.URL")
    private val html = DataFlavor("text/html;class=java.lang.String")

    private fun source(values: Map<DataFlavor, Any>): Transferable =
        object : Transferable {
            override fun getTransferDataFlavors(): Array<DataFlavor> = values.keys.toTypedArray()

            override fun isDataFlavorSupported(flavor: DataFlavor): Boolean = flavor in values

            override fun getTransferData(flavor: DataFlavor): Any =
                values[flavor] ?: throw UnsupportedFlavorException(flavor)
        }

    @Test
    fun `native URL is exact and does not borrow text or unescape literal entities`() {
        val originals =
            listOf(
                "https://example.invalid/pay?q=a%20b&item=1#section",
                "https://example.invalid/?literal=&amp;&numeric=&#38;&encoded=%26amp%3B",
                "https://example.invalid/?a=1&&b=2&trailing=",
                "https://example.invalid/中文?q=你好&other=世界",
            )
        for (original in originals) {
            for (text in listOf("Anchor title", "https://other.invalid/?different=true", original)) {
                @Suppress("DEPRECATION")
                val delegate =
                    source(
                        mapOf(
                            awtUrl to URL(original.replace("&", "&amp;")),
                            DataFlavor.stringFlavor to text,
                            html to "<a href='unchanged'>  label\t</a>\r\n",
                        ),
                    )
                val captured = MacosUrlTransferable(delegate, original)
                assertEquals(original, captured.getTransferData(MacosUrlTransferable.NATIVE_URL))
                assertEquals(text, captured.getTransferData(DataFlavor.stringFlavor))
                assertEquals(delegate.getTransferData(html), captured.getTransferData(html))
                assertFalse(captured.isDataFlavorSupported(awtUrl))
                assertEquals(1, captured.transferDataFlavors.count { it.isMimeTypeEqual("application/x-java-url") })
                assertEquals("application/x-java-url", MacosUrlTransferable.NATIVE_URL.humanPresentableName)
            }
        }
    }

    @Test
    fun `URL capture does not require a plaintext flavor`() {
        val original = "https://example.invalid/?a=1&b=%26#end"
        val captured = MacosUrlTransferable(source(emptyMap()), original)
        assertTrue(captured.isDataFlavorSupported(MacosUrlTransferable.NATIVE_URL))
        assertFalse(captured.isDataFlavorSupported(DataFlavor.stringFlavor))
        assertEquals(original, captured.getTransferData(MacosUrlTransferable.NATIVE_URL))
    }
}
