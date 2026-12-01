package com.destroyedteam.nemessixpaste.ui.paste.side

import com.destroyedteam.nemessixpaste.paste.PasteState
import com.destroyedteam.nemessixpaste.ui.paste.side.preview.normalizeSidePasteMetadata
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class SidePasteAccessiblePreviewTest {
    @Test
    fun shortPreviewPreservesIndentationBlankLinesAndUnicode() {
        val text = "    spaces\n\ttab\n\n中文 😀  "
        assertEquals(text, boundedSidePasteAccessiblePreview(text))
    }

    @Test
    fun fullUrlIsNotDecodedOrUnescapedForSpeech() {
        val text = "https://example.invalid/?literal=&amp;&encoded=%26amp%3B#part"
        assertEquals(text, boundedSidePasteAccessiblePreview(text))
        assertEquals("Link: $text", sidePasteAccessibleTitle("Link", text))
    }

    @Test
    fun longPreviewHasAHardLimitAndDoesNotSplitSurrogatePair() {
        val text = "x".repeat(238) + "😀" + "z".repeat(10000)
        val preview = boundedSidePasteAccessiblePreview(text)
        assertEquals("x".repeat(238) + "…", preview)
        assertTrue(preview.length <= 240)
        assertFalse(preview.dropLast(1).last().isHighSurrogate())
        assertEquals("😀", text.substring(238, 240))
    }

    @Test
    fun exactlyBoundedPreviewDoesNotGainAnEllipsis() {
        val text = "x".repeat(238) + "😀"
        assertEquals(text, boundedSidePasteAccessiblePreview(text))
    }

    @Test
    fun summaryIsLimitedToFourLinesWithoutChangingTheSource() {
        val text = "one\n    two\n\tthree\nfour\nfive"
        assertEquals("one\n    two\n\tthree\nfour…", boundedSidePasteAccessiblePreview(text))
        assertTrue(text.endsWith("\nfive"))
    }

    @Test
    fun truncationDoesNotSplitCrLf() {
        val text = "one\r\ntwo\r\nthree\r\nfour\r\nfive"
        assertEquals("one\r\ntwo\r\nthree\r\nfour…", boundedSidePasteAccessiblePreview(text))
    }

    @Test
    fun unavailableContentRetainsTheCardName() {
        assertEquals("Image", sidePasteAccessibleTitle("Image", ""))
        assertEquals("Text", sidePasteAccessibleTitle("Text", " \t\n"))
    }

    @Test
    fun customNameAndContentAreBothAvailableWithoutDuplicateLabels() {
        assertEquals("Work note: hello", sidePasteAccessibleTitle("Work note", "hello"))
        assertEquals("hello", sidePasteAccessibleTitle("hello", "hello"))
        assertEquals("hello", sidePasteAccessibleTitle("", "hello"))
    }

    @Test
    fun urlSummaryDoesNotExpandBeyondTheVisibleMetadataProjection() {
        val visibleMetadata =
            normalizeSidePasteMetadata(listOf("First title line\nSecond title line", "https://example.invalid/hidden"))
        assertEquals(
            "First title line\nSecond title line",
            boundedSidePasteAccessiblePreview(visibleMetadata.joinToString("\n")),
        )
    }

    @Test
    fun fileSummaryUsesTheSameTwoNonEmptyMetadataLines() {
        val visibleMetadata = normalizeSidePasteMetadata(listOf("  first.txt\n\n second.txt\nthird.txt ", "3 files"))
        assertEquals("first.txt\nsecond.txt", boundedSidePasteAccessiblePreview(visibleMetadata.joinToString("\n")))
    }

    @Test
    fun hiddenOffscreenAndLoadingCardsCannotPublishAnExcerpt() {
        for (show in listOf(false, true)) {
            for (visible in listOf(false, true)) {
                assertEquals(show && visible, shouldExposeSidePasteAccessiblePreview(show, visible, PasteState.LOADED))
                assertFalse(shouldExposeSidePasteAccessiblePreview(show, visible, PasteState.LOADING))
                assertFalse(shouldExposeSidePasteAccessiblePreview(show, visible, PasteState.DELETED))
                assertFalse(shouldExposeSidePasteAccessiblePreview(show, visible, 999))
            }
        }
    }

    @Test
    fun metadataReplacementUsesReferenceIdentityInsteadOfStructuralEquality() {
        class Item {
            override fun equals(other: Any?): Boolean = error("Must not traverse clipboard metadata")

            override fun hashCode(): Int = error("Must not traverse clipboard metadata")
        }
        val first = Item()
        val second = Item()
        assertEquals(SidePastePreviewIdentity(first), SidePastePreviewIdentity(first))
        assertNotEquals(SidePastePreviewIdentity(first), SidePastePreviewIdentity(second))
        assertEquals(System.identityHashCode(first), SidePastePreviewIdentity(first).hashCode())
    }

    @Test
    fun lateImageOrFileRequestCannotReplaceTheCurrentPreview() {
        val oldRequest = Any()
        val currentRequest = Any()
        assertFalse(isCurrentSidePreviewRequest(currentRequest, oldRequest))
        assertFalse(isCurrentSidePreviewRequest(currentRequest, null))
        assertTrue(isCurrentSidePreviewRequest(currentRequest, currentRequest))
    }
}
