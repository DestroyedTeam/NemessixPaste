package com.destroyedteam.nemessixpaste.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import com.destroyedteam.nemessixpaste.ui.management.LocalManagementPalette
import com.destroyedteam.nemessixpaste.ui.management.ManagementTheme
import com.destroyedteam.nemessixpaste.ui.theme.LocalSystemContrast
import com.destroyedteam.nemessixpaste.ui.theme.SystemContrastPalette
import com.destroyedteam.nemessixpaste.ui.theme.contrastFixture
import javax.swing.SwingUtilities
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

@OptIn(ExperimentalComposeUiApi::class)
class MainWindowTitlebarTest {

    private fun findByTag(
        node: SemanticsNode,
        tag: String,
    ): SemanticsNode? {
        if (node.config.getOrNull(SemanticsProperties.TestTag) == tag) return node
        for (child in node.children) {
            findByTag(child, tag)?.let { return it }
        }
        return null
    }

    @Test
    fun `windows and linux custom titlebar renders 20dp Tile N brand mark across light dark and high contrast`() {
        val cases: List<Triple<Boolean, SystemContrastPalette?, String>> =
            listOf(
                Triple(false, null, "windows"),
                Triple(true, null, "windows"),
                Triple(false, contrastFixture(), "windows"),
            )

        for ((dark, contrast, target) in cases) {
            SwingUtilities.invokeAndWait {
                val scene =
                    ImageComposeScene(width = 960, height = 160, density = Density(2f, 1f)) {
                        CompositionLocalProvider(LocalSystemContrast provides contrast) {
                            MaterialTheme(colorScheme = if (dark) darkColorScheme() else lightColorScheme()) {
                                ManagementTheme(target) {
                                    ManagementWindowTitlebar(
                                        isMac = false,
                                        title = "NemessixPaste",
                                        palette = LocalManagementPalette.current,
                                        minimizeLabel = "Minimize",
                                        maximizeLabel = "Maximize",
                                        hideLabel = "Close",
                                        onMinimize = {},
                                        onToggleZoom = {},
                                        onHide = {},
                                    )
                                }
                            }
                        }
                    }
                try {
                    scene.render(0L).close()
                    scene.render(16_666_667L).close()
                    val root = scene.semanticsOwners.first().unmergedRootSemanticsNode
                    val bar = assertNotNull(findByTag(root, "management.titlebar"))
                    assertEquals(92, (bar.boundsInRoot.height).toInt(), "46dp * 2x density = 92px")

                    val brand = assertNotNull(findByTag(root, "brand.n"))
                    assertEquals(40, brand.boundsInRoot.width.toInt(), "20dp * 2x density = 40px")
                    assertEquals(40, brand.boundsInRoot.height.toInt(), "20dp * 2x density = 40px")
                    assertEquals(Role.Image, brand.config[SemanticsProperties.Role])
                    assertEquals(listOf("NemessixPaste"), brand.config[SemanticsProperties.ContentDescription])

                    assertNotNull(findByTag(root, "window.minimize-management"))
                    assertNotNull(findByTag(root, "window.zoom-management"))
                    assertNotNull(findByTag(root, "window.hide-management"))
                } finally {
                    scene.close()
                }
            }
        }
    }

    @Test
    fun `macos titlebar keeps centered 52dp chrome without custom brand mark or window buttons`() {
        SwingUtilities.invokeAndWait {
            val scene =
                ImageComposeScene(width = 960, height = 80, density = Density(1f, 1f)) {
                    MaterialTheme(colorScheme = lightColorScheme()) {
                        ManagementTheme("macos") {
                            ManagementWindowTitlebar(
                                isMac = true,
                                title = "NemessixPaste",
                                palette = LocalManagementPalette.current,
                                minimizeLabel = "Minimize",
                                maximizeLabel = "Maximize",
                                hideLabel = "Close",
                                onMinimize = {},
                                onToggleZoom = {},
                                onHide = {},
                            )
                        }
                    }
                }
            try {
                scene.render(0L).close()
                scene.render(16_666_667L).close()
                val root = scene.semanticsOwners.first().unmergedRootSemanticsNode
                val bar = assertNotNull(findByTag(root, "management.titlebar"))
                assertEquals(52, bar.boundsInRoot.height.toInt())
                assertNull(findByTag(root, "brand.n"))
                assertNull(findByTag(root, "window.minimize-management"))
            } finally {
                scene.close()
            }
        }
    }
}
