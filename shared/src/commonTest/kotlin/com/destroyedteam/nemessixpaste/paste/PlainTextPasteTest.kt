package com.destroyedteam.nemessixpaste.paste

import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createHtmlPasteItem
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createTextPasteItem
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createUrlPasteItem
import com.destroyedteam.nemessixpaste.paste.item.PasteItem
import com.destroyedteam.nemessixpaste.paste.item.TextPasteItem
import com.destroyedteam.nemessixpaste.utils.getJsonUtils
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class PlainTextPasteTest {
    @Suppress("unused")
    private val jsonUtils = getJsonUtils()

    @Test
    fun `link uses verbatim URL not title or another text representation`() {
        val url = "http://example.invalid:60007/path/%2F?q=a%20b&token=synthetic#section"
        val data = history(createUrlPasteItem(url = url), createTextPasteItem(text = "Display title"))
        assertEquals(url, text(data))
    }

    @Test
    fun `link does not require URL parsing or protocol support`() {
        assertEquals("custom-app://open/a%2Fb", text(history(createUrlPasteItem(url = "custom-app://open/a%2Fb"))))
    }

    @Test
    fun `HTML prefers captured plain text with all whitespace untouched`() {
        val original = " \r\n\tfun main() {\r\n\t\tprintln(\"a  b\")\r\n}\r\n\r\n\u00a0tail  \\n\t "
        val data = history(createHtmlPasteItem(html = "<p>Different preview</p>"), createTextPasteItem(text = original))
        assertEquals(original, text(data))
    }

    @Test
    fun `HTML without plain text preserves code indentation and decodes entities`() {
        val html = "<pre>\tfun main() {\n    print(&quot;a  b&quot;)\n}\n\n  &lt;tail&gt;&nbsp; </pre>"
        assertEquals(
            "\tfun main() {\n    print(\"a  b\")\n}\n\n  <tail>\u00a0 ",
            text(history(createHtmlPasteItem(html = html))),
        )
    }

    @Test
    fun `HTML fallback keeps block and explicit line breaks without markup`() {
        val html = "<div>one<br>two<br><br>three</div><p>four</p><div>five</div>"
        assertEquals("one\ntwo\n\nthree\nfour\nfive", text(history(createHtmlPasteItem(html = html))))
    }

    @Test
    fun `HTML fallback separates table cells and rows`() {
        val html = "<table><tr><td>a</td><td>b</td></tr><tr><td>c</td><td>d</td></tr></table>"
        assertEquals("a\tb\nc\td", text(history(createHtmlPasteItem(html = html))))
    }

    @Test
    fun `HTML fallback excludes executable hidden and metadata content without fetching resources`() {
        val html =
            "<head><title>Not selected</title><style>body{}</style></head><body>visible" +
                "<script>secret()</script><span hidden>hidden</span><template>template</template>" +
                "<img src='https://example.invalid/pixel'><a href='https://example.invalid'> link</a></body>"
        assertEquals("visible link", text(history(createHtmlPasteItem(html = html))))
    }

    @Test
    fun `HTML fallback does not interpret literal backslash n as a newline`() {
        assertEquals("  a\\nb  ", text(history(createHtmlPasteItem(html = "<pre>  a\\nb  </pre>"))))
    }

    @Test
    fun `conversion is full length not a preview or search summary`() {
        val original = "\tFull  line\n".repeat(5000)
        assertEquals(original, text(history(createHtmlPasteItem(html = "<pre>$original</pre>"))))
    }

    @Test
    fun `whitespace-only text is still pasteable`() {
        val data = history(createHtmlPasteItem(html = "<p>Not used</p>"), createTextPasteItem(text = " \t\r\n  "))
        assertEquals(" \t\r\n  ", text(data))
    }

    @Test
    fun `empty captured text falls back to the HTML text`() {
        val data = history(createHtmlPasteItem(html = "<p>Available</p>"), createTextPasteItem(text = ""))
        assertEquals("Available", text(data))
    }

    @Test
    fun `empty HTML fails closed instead of pasting stale clipboard contents`() {
        assertNull(history(createHtmlPasteItem(html = "<p><img src='https://example.invalid'></p>")).asPlainTextPaste())
    }

    @Test
    fun `converted payload has only text but does not mutate stored data or recency`() {
        val html = createHtmlPasteItem(html = "<p>rich</p>")
        val data = history(html, createTextPasteItem(text = "plain"))
        val stored = data.toStoredJson()
        val converted = assertNotNull(data.asPlainTextPaste())
        assertEquals(PasteType.TEXT_TYPE, converted.getType())
        assertEquals(1, converted.getPasteAppearItems().size)
        assertTrue(converted.pasteCollection.pasteItems.isEmpty())
        assertEquals(data.id, converted.id)
        assertEquals(data.createTime, converted.createTime)
        assertEquals(data.appInstanceId, converted.appInstanceId)
        assertEquals(data.source, converted.source)
        assertEquals(stored, data.toStoredJson())
        assertSame(html, data.pasteAppearItem)
        assertEquals(PasteType.HTML_TYPE, data.getType())
    }

    @Test
    fun `only loaded Link and HTML items expose plain text paste`() {
        val data = history(createUrlPasteItem(url = "https://example.invalid"))
        assertTrue(data.supportsPlainTextPaste())
        assertFalse(data.copy(pasteState = PasteState.LOADING).supportsPlainTextPaste())
        assertNull(data.copy(pasteState = PasteState.LOADING).asPlainTextPaste())
        for (type in listOf(PasteType.TEXT_TYPE, PasteType.IMAGE_TYPE, PasteType.FILE_TYPE, PasteType.RTF_TYPE)) {
            assertFalse(data.copy(pasteType = type.type).supportsPlainTextPaste())
            assertNull(data.copy(pasteType = type.type).asPlainTextPaste())
        }
    }

    private fun text(data: PasteData): String =
        assertIs<TextPasteItem>(assertNotNull(data.asPlainTextPaste()).pasteAppearItem).text

    private fun history(
        item: PasteItem,
        vararg alternate: PasteItem,
    ): PasteData =
        PasteData(
            id = 42L,
            appInstanceId = "plain-text-test",
            pasteAppearItem = item,
            pasteCollection = PasteCollection(alternate.toList()),
            pasteType = item.getPasteType().type,
            size = item.size,
            hash = item.hash,
            pasteState = PasteState.LOADED,
            source = "Test source",
            createTime = 1234L,
        )
}
