package com.destroyedteam.nemessixpaste.platform.windows.html

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class HTMLCodecFidelityTest {

    @Test
    fun `existing html document keeps every whitespace byte and final character`() {
        val html =
            "<html>\r\n" +
                "<body>\n" +
                "\t<pre>  first\r\n\r\nsecond\t\u00A0 </pre>\n" +
                "</body>\r\n" +
                "</html>"

        val clipboardBytes = HTMLCodec.convertToHTMLFormat(html)

        assertFalse(clipboardBytes.last() == 0.toByte(), "The AWT text bridge appends the native terminator")
        assertContentEquals(html.encodeToByteArray(), readSection(clipboardBytes, EHTMLReadMode.HTML_READ_ALL))
        assertContentEquals(html.encodeToByteArray(), readSection(clipboardBytes, EHTMLReadMode.HTML_READ_FRAGMENT))
        assertOffsetsAreByteExact(clipboardBytes)
    }

    @Test
    fun `explicit fragment keeps surrounding context and fragment whitespace byte exactly`() {
        val fragment = "\t<pre>  alpha\r\n\r\nbeta\n\u4e2d\u6587\u00A0\t </pre>\r\n"
        val html =
            "<html>\r\n" +
                "<head><style>pre { white-space: pre-wrap; }</style></head>\n" +
                "<body>\r\n" +
                "<!--StartFragment-->" +
                fragment +
                "<!--EndFragment-->\n" +
                "<footer>context after fragment</footer>\r\n" +
                "</body>\n" +
                "</html>"

        val clipboardBytes = HTMLCodec.convertToHTMLFormat(html)

        assertContentEquals(html.encodeToByteArray(), readSection(clipboardBytes, EHTMLReadMode.HTML_READ_ALL))
        assertContentEquals(fragment.encodeToByteArray(), readSection(clipboardBytes, EHTMLReadMode.HTML_READ_FRAGMENT))
        assertOffsetsAreByteExact(clipboardBytes)
    }

    private fun readSection(
        clipboardBytes: ByteArray,
        mode: EHTMLReadMode,
    ): ByteArray = HTMLCodec(clipboardBytes.inputStream(), mode).use { it.readBytes() }

    private fun assertOffsetsAreByteExact(clipboardBytes: ByteArray) {
        val startHtml = readOffset(clipboardBytes, HTMLCodec.START_HTML)
        val endHtml = readOffset(clipboardBytes, HTMLCodec.END_HTML)
        val startFragment = readOffset(clipboardBytes, HTMLCodec.START_FRAGMENT)
        val endFragment = readOffset(clipboardBytes, HTMLCodec.END_FRAGMENT)

        assertEquals('<'.code.toByte(), clipboardBytes[startHtml])
        assertEquals(clipboardBytes.size, endHtml)
        assertFalse(startFragment > endFragment)
        assertFalse(endFragment > endHtml)
    }

    private fun readOffset(
        clipboardBytes: ByteArray,
        key: String,
    ): Int {
        val header = clipboardBytes.toString(Charsets.UTF_8).substringBefore("<html", missingDelimiterValue = "")
        val value =
            header
                .lineSequence()
                .first { it.startsWith(key) }
                .substring(key.length)
                .trim()
        return value.toInt()
    }
}
