package com.destroyedteam.nemessixpaste.ui.theme

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

class ContrastTextSelectionTest {
    @Test
    fun `selection paint preserves every whitespace and original offset mapping`() {
        val input = AnnotatedString("  fun test() {\n\treturn  1\n}  ")
        val original = VisualTransformation.None.filter(input)
        val result = contrastSelectionTransformation(TextRange(2, 12), contrastFixture()).filter(input)
        assertEquals(input.text, result.text.text)
        assertSame(original.offsetMapping, result.offsetMapping)
        assertEquals(
            contrastFixture().highlightText,
            result.text.spanStyles
                .single()
                .item.color,
        )
        assertEquals(
            2,
            result.text.spanStyles
                .single()
                .start,
        )
        assertEquals(
            12,
            result.text.spanStyles
                .single()
                .end,
        )
    }

    @Test
    fun `disabled overlay and collapsed selection return the original transformation verbatim`() {
        val transform = VisualTransformation { TransformedText(it, OffsetMapping.Identity) }
        assertSame(transform, contrastSelectionTransformation(TextRange(0, 4), null, transform))
        assertSame(transform, contrastSelectionTransformation(TextRange(2), contrastFixture(), transform))
    }

    @Test
    fun `reverse selections respect an existing transformation and do not replace its offset map`() {
        val offsets =
            object : OffsetMapping {
                override fun originalToTransformed(offset: Int) = offset + 2

                override fun transformedToOriginal(offset: Int) = (offset - 2).coerceAtLeast(0)
            }
        val original = VisualTransformation { TransformedText(AnnotatedString("> " + it.text), offsets) }
        val result =
            contrastSelectionTransformation(
                TextRange(5, 1),
                contrastFixture(),
                original,
            ).filter(AnnotatedString("abcdef"))
        assertEquals("> abcdef", result.text.text)
        assertSame(offsets, result.offsetMapping)
        assertEquals(
            3,
            result.text.spanStyles
                .single()
                .start,
        )
        assertEquals(
            7,
            result.text.spanStyles
                .single()
                .end,
        )
    }

    @Test
    fun `stale selected range is bounded to the currently rendered string`() {
        val result = contrastSelectionTransformation(TextRange(1, 90), contrastFixture()).filter(AnnotatedString("abc"))
        assertEquals(
            1,
            result.text.spanStyles
                .single()
                .start,
        )
        assertEquals(
            3,
            result.text.spanStyles
                .single()
                .end,
        )
    }
}
