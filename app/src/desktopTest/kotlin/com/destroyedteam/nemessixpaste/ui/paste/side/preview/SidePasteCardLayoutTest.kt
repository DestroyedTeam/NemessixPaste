package com.destroyedteam.nemessixpaste.ui.paste.side.preview

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SidePasteCardLayoutTest {

    @Test
    fun `226dp card matches the frozen d9r2 internal geometry`() {
        val layout = calculateSidePasteCardLayout(226f)

        assertEquals(12f, layout.horizontalPaddingDp)
        assertEquals(0f, layout.titleTopDp)
        assertEquals(64f, layout.previewTopDp)
        assertEquals(118f, layout.previewHeightDp)
        assertEquals(188f, layout.metadataTopDp)
        assertEquals(32f, layout.metadataHeightDp)
        assertEquals(226f, layout.footerTopDp)
        assertEquals(0f, layout.footerHeightDp)
    }

    @Test
    fun `all supported card heights keep header preview and metadata disjoint`() {
        listOf(170f, 200f, 226f, 340f).forEach { height ->
            val layout = calculateSidePasteCardLayout(height)
            val previewBottom = layout.previewTopDp + layout.previewHeightDp
            val metadataBottom = layout.metadataTopDp + layout.metadataHeightDp

            assertTrue(layout.previewHeightDp > 0f, "preview at $height")
            assertTrue(previewBottom <= layout.metadataTopDp, "preview metadata at $height")
            assertTrue(metadataBottom <= layout.footerTopDp, "metadata card end at $height")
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
        assertEquals(14f, sidePasteHorizontalPadding(basePaddingDp = 14f, selected = false))
    }

    @Test
    fun `code-like text gets code kind while prose stays text`() {
        assertTrue(isCodeLikeText("fun paste(item: Item) {\n    router.send(item)\n}"))
        assertTrue(isCodeLikeText("plain words", title = "ClipboardRouter.kt"))
        assertFalse(isCodeLikeText("A short clipboard note with ordinary punctuation."))
        assertEquals("CODE", sidePasteKind("text", "val answer = 42"))
        assertEquals("HTML", sidePasteKind("html"))
    }

    @Test
    fun `unresolved path previews render a fallback instead of a blank card`() {
        assertTrue(shouldRenderUnavailablePathFallback(0))
        assertTrue(shouldRenderUnavailablePathFallback(-1))
        assertFalse(shouldRenderUnavailablePathFallback(1))
        assertFalse(shouldRenderUnavailablePathFallback(3))
    }
}
