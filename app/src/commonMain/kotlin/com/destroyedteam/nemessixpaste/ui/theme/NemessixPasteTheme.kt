package com.destroyedteam.nemessixpaste.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import com.destroyedteam.nemessixpaste.ui.LocalThemeExtState
import com.destroyedteam.nemessixpaste.ui.LocalThemeState
import com.destroyedteam.nemessixpaste.ui.base.rememberUserSelectedFont
import com.destroyedteam.nemessixpaste.ui.base.withCustomFonts
import com.destroyedteam.nemessixpaste.ui.theme.ThemeState.Companion.createThemeState
import org.koin.compose.koinInject

object NemessixPasteTheme {

    @Composable
    fun Theme(content: @Composable () -> Unit) {
        val themeDetector = koinInject<ThemeDetector>()

        val themeConfig by themeDetector.themeConfig.collectAsState()
        val systemContrast by themeDetector.systemContrast.collectAsState()
        val systemDarkOverride by themeDetector.systemDarkOverride.collectAsState()

        // Dynamic since Compose Multiplatform 1.12 on macOS/Windows; Linux uses
        // the XDG Desktop Portal Settings color-scheme override when available.
        val isSystemInDark = systemDarkOverride ?: isSystemInDarkTheme()

        val userSelectedFont by rememberUserSelectedFont()

        val themeState =
            remember(themeConfig, isSystemInDark, systemContrast) {
                val normal = createThemeState(themeConfig, isSystemInDark)
                normal.copy(colorScheme = resolveContrastColorScheme(normal.colorScheme, systemContrast))
            }

        val themeExt = resolveContrastThemeExt(ThemeExt.buildThemeExt(themeState.isCurrentThemeDark), systemContrast)

        CompositionLocalProvider(LocalThemeExtState provides themeExt, LocalSystemContrast provides systemContrast) {
            MaterialTheme(
                colorScheme = themeState.colorScheme,
                typography = MaterialTheme.typography.withCustomFonts(userSelectedFont),
            ) {
                CompositionLocalProvider(
                    LocalThemeState provides themeState,
                    LocalTextSelectionColors provides
                        (
                            systemContrast?.let { TextSelectionColors(it.highlight, it.highlight) }
                                ?: LocalTextSelectionColors.current
                        ),
                ) {
                    content()
                }
            }
        }
    }
}
