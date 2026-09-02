package com.crosspaste.ui.paste.side.preview

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SidePasteCardLayoutTest {

    @Test
    fun `252dp card matches the frozen d4 internal geometry`() {
        val layout = calculateSidePasteCardLayout(252f)

        assertEquals(14f, layout.horizontalPaddingDp)
        assertEquals(14f, layout.titleTopDp)
        assertEquals(72f, layout.previewTopDp)
        assertEquals(82f, layout.previewHeightDp)
        assertEquals(164f, layout.metadataTopDp)
        assertEquals(36f, layout.metadataHeightDp)
        assertEquals(220f, layout.footerTopDp)
        assertEquals(32f, layout.footerHeightDp)
    }

    @Test
    fun `all supported card heights keep preview metadata and footer disjoint`() {
        listOf(170f, 200f, 252f, 340f).forEach { height ->
            val layout = calculateSidePasteCardLayout(height)
            val previewBottom = layout.previewTopDp + layout.previewHeightDp
            val metadataBottom = layout.metadataTopDp + layout.metadataHeightDp

            assertTrue(layout.previewHeightDp > 0f, "preview at $height")
            assertTrue(previewBottom <= layout.metadataTopDp, "preview metadata at $height")
            assertTrue(metadataBottom <= layout.footerTopDp, "metadata footer at $height")
            assertEquals(height, layout.footerTopDp + layout.footerHeightDp, 0.001f)
        }
    }

    @Test
    fun `metadata policy trims blanks and exposes at most two lines`() {
        assertEquals(
            listOf("first", "second"),
            normalizeSidePasteMetadata(listOf(" first \n", "", " second\nthird")),
        )
    }

    @Test
    fun `footer hint follows selection without changing paste behavior`() {
        assertEquals("paste_card_enter_hint", sidePasteFooterHintKey(selected = true))
        assertEquals("paste_card_arrow_hint", sidePasteFooterHintKey(selected = false))
        assertEquals(14f, sidePasteHorizontalPadding(basePaddingDp = 14f, selected = true))
        assertEquals(16f, sidePasteHorizontalPadding(basePaddingDp = 14f, selected = false))
    }

    @Test
    fun `code-like text gets code kind while prose stays text`() {
        assertTrue(isCodeLikeText("fun paste(item: Item) {\n    router.send(item)\n}"))
        assertTrue(isCodeLikeText("plain words", title = "ClipboardRouter.kt"))
        assertFalse(isCodeLikeText("A short clipboard note with ordinary punctuation."))
        assertEquals("CODE", sidePasteKind("text", "val answer = 42"))
        assertEquals("HTML", sidePasteKind("html"))
    }
}
