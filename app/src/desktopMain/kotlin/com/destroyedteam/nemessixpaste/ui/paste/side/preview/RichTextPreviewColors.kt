package com.destroyedteam.nemessixpaste.ui.paste.side.preview

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import com.destroyedteam.nemessixpaste.ui.theme.SystemContrastPalette
import com.destroyedteam.nemessixpaste.utils.ColorAccessibility

internal data class RichTextPreviewColors(
    val background: Color,
    val foreground: Color,
)

/** Presentation only: never normalize or rewrite the original HTML/RTF clipboard representation. */
internal fun richTextPreviewColors(
    metadataBackground: Color,
    themeBackground: Color,
    normalText: Color,
    inverseText: Color,
    isNormalThemeDark: Boolean,
    contrast: SystemContrastPalette?,
): RichTextPreviewColors {
    if (contrast != null) return RichTextPreviewColors(contrast.window, contrast.windowText)
    val background =
        if (metadataBackground ==
            Color.Transparent
        ) {
            themeBackground
        } else {
            metadataBackground.compositeOver(themeBackground)
        }
    val foreground = if (ColorAccessibility.isDarkColor(background) == isNormalThemeDark) normalText else inverseText
    return RichTextPreviewColors(background, foreground)
}
