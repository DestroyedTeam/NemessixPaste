package com.destroyedteam.nemessixpaste.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import com.destroyedteam.nemessixpaste.ui.contextmenu.ContextMenuColors
import com.destroyedteam.nemessixpaste.ui.contextmenu.contrastContextMenuColors
import com.destroyedteam.nemessixpaste.ui.management.managementPalette
import com.destroyedteam.nemessixpaste.ui.paste.side.preview.richTextPreviewColors
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** Deliberately different colors per role: these are fixtures, not hardcoded Windows presets. */
internal fun contrastFixture() =
    SystemContrastPalette(
        window = Color(0xFF000000),
        windowText = Color(0xFFFFFFFF),
        highlight = Color(0xFFD6B4FD),
        highlightText = Color(0xFF2B2B2B),
        buttonFace = Color(0xFF102030),
        buttonText = Color(0xFFFFEE32),
        grayText = Color(0xFFA6A6A6),
        hotlight = Color(0xFF8080FF),
    )

class SystemContrastTest {
    private val hc = contrastFixture()

    @Test
    fun `material roles always pair foreground and background without alpha`() {
        val actual = resolveContrastColorScheme(NemessixPasteColor.lightColorScheme, hc)
        assertEquals(hc.window, actual.background)
        assertEquals(hc.window, actual.surfaceContainerHighest)
        assertEquals(hc.windowText, actual.onSurfaceVariant)
        assertEquals(hc.highlight, actual.primary)
        assertEquals(hc.highlightText, actual.onPrimary)
        assertEquals(hc.highlightText, actual.onSecondaryContainer)
        assertEquals(hc.windowText, actual.outlineVariant)
        assertEquals(Color.Transparent, actual.surfaceTint)
    }

    @Test
    fun `disabling contrast restores exact saved light dark and system resolution`() {
        for (follow in listOf(false, true)) {
            for (userDark in listOf(false, true)) {
                for (systemDark in listOf(false, true)) {
                    val config = ThemeConfig(NemessixPasteColor, follow, userDark)
                    val normal = ThemeState.createThemeState(config, systemDark)
                    val active = normal.copy(colorScheme = resolveContrastColorScheme(normal.colorScheme, hc))
                    assertEquals(normal.isCurrentThemeDark, active.isCurrentThemeDark)
                    assertEquals(config, ThemeConfig(active.themeColor, active.isFollowSystem, active.isUserInDark))
                    assertSame(normal.colorScheme, resolveContrastColorScheme(normal.colorScheme, null))
                }
            }
        }
    }

    @Test
    fun `shelf metadata and disabled text use distinct roles`() {
        val colors = resolveSearchShelfColors(false, hc)
        assertEquals(hc.window, colors.chrome)
        assertEquals(hc.windowText, colors.secondary)
        assertEquals(hc.highlightText, colors.onPrimary)
        assertEquals(hc.windowText, colors.divider)
        assertEquals(1f, colors.divider.alpha)
    }

    @Test
    fun `normal shelf and theme extension are untouched`() {
        assertSame(DirectionBSearchColors.light, resolveSearchShelfColors(false, null))
        assertSame(DirectionBSearchColors.dark, resolveSearchShelfColors(true, null))
        val original = ThemeExt.buildThemeExt(true)
        assertSame(original, resolveContrastThemeExt(original, null))
        val contrast = resolveContrastThemeExt(original, hc)
        assertEquals(hc.windowText, contrast.mutedText)
        assertEquals(original.htmlTypeIconData.imageVector, contrast.htmlTypeIconData.imageVector)
        assertEquals(hc.windowText, contrast.htmlTypeIconData.color)
    }

    @Test
    fun `UI alpha becomes opaque only with contrast active`() {
        assertEquals(hc.windowText.copy(alpha = 0.72f), contrastAwareAlpha(hc.windowText, 0.72f, null))
        assertEquals(hc.windowText, contrastAwareAlpha(hc.windowText, 0.72f, hc))
    }

    @Test
    fun `management maps selected and ordinary button foregrounds separately`() {
        val actual = managementPalette("windows", false, hc)
        assertTrue(actual.isHighContrast)
        assertEquals(hc.highlight, actual.selection)
        assertEquals(hc.highlightText, actual.onSelection)
        assertEquals(hc.highlightText, actual.onAction)
        assertEquals(hc.buttonFace, actual.buttonFace)
        assertEquals(hc.buttonText, actual.buttonText)
        assertEquals(hc.grayText, actual.disabledText)
        assertEquals(hc.windowText, actual.secondary)
        assertEquals(hc.hotlight, actual.link)
        assertEquals(1f, actual.border.alpha)
        assertEquals(managementPalette("windows", false).groupRadius, actual.groupRadius)
    }

    @Test
    fun `non Windows management never adopts injected Windows snapshot`() {
        for (target in listOf("macos", "linux-generic")) {
            for (dark in listOf(false, true)) {
                assertEquals(managementPalette(target, dark), managementPalette(target, dark, hc))
            }
        }
    }

    @Test
    fun `normal management dark selection restores the original alpha composite`() {
        val normal = managementPalette("windows", true)
        assertFalse(normal.isHighContrast)
        assertEquals(Color(0xFF0067C0).copy(alpha = 0.164706f), normal.selection)
        assertEquals(normal.selection.compositeOver(Color(0xFF20232A)), normal.selection.compositeOver(normal.sidebar))
        assertEquals(Color(0xFF8CC2FF), normal.link)
        assertEquals(normal, managementPalette("windows", true, null))
    }

    @Test
    fun `a custom light contrast snapshot does not reuse Night sky or saved dark colors`() {
        val custom =
            hc.copy(
                window = Color.White,
                windowText = Color.Black,
                highlight = Color(0xFF663399),
                highlightText = Color(0xFFFFEE00),
            )
        val actual = resolveSearchShelfColors(true, custom)
        assertEquals(Color.White, actual.shelf)
        assertEquals(custom.highlightText, actual.onPrimary)
        assertEquals(custom.windowText, actual.secondary)
    }

    @Test
    fun `menu hover text divider and popup use the same complete OS snapshot`() {
        val normal = ContextMenuColors(Color.White, Color.Black, Color.Blue)
        assertSame(normal, contrastContextMenuColors(normal, null))
        val actual = contrastContextMenuColors(normal, hc)
        assertEquals(hc.window, actual.surface)
        assertEquals(hc.windowText, actual.text)
        assertEquals(hc.highlight, actual.itemHover)
        assertEquals(hc.highlightText, actual.itemHoverText)
        assertEquals(hc.windowText, actual.divider)
    }

    @Test
    fun `rich preview ignores source background metadata only in contrast mode`() {
        for (background in listOf(
            Color.Transparent,
            Color.Red,
            Color.White,
            Color.Black,
            Color.Green.copy(alpha = 0.5f),
        )) {
            val actual = richTextPreviewColors(background, Color.White, Color.Black, Color.White, false, hc)
            assertEquals(hc.window, actual.background)
            assertEquals(hc.windowText, actual.foreground)
        }
        val normal = richTextPreviewColors(Color.Black, Color.White, Color.Black, Color.White, false, null)
        assertEquals(Color.Black, normal.background)
        assertEquals(Color.White, normal.foreground)
    }
}
