package com.destroyedteam.nemessixpaste.ui.theme

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation

/** Only paint changes. Offsets, characters, selection, IME composition and clipboard data stay intact. */
internal fun contrastSelectionTransformation(
    selection: TextRange,
    contrast: SystemContrastPalette?,
    original: VisualTransformation = VisualTransformation.None,
): VisualTransformation {
    if (contrast == null || selection.collapsed) return original
    return VisualTransformation { text ->
        val transformed = original.filter(text)
        val start = transformed.offsetMapping.originalToTransformed(selection.min.coerceIn(0, text.length))
        val end = transformed.offsetMapping.originalToTransformed(selection.max.coerceIn(0, text.length))
        val painted =
            AnnotatedString
                .Builder(transformed.text)
                .apply {
                    addStyle(
                        SpanStyle(color = contrast.highlightText),
                        start.coerceIn(0, transformed.text.length),
                        end.coerceIn(0, transformed.text.length),
                    )
                }.toAnnotatedString()
        TransformedText(painted, transformed.offsetMapping)
    }
}
