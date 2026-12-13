package com.destroyedteam.nemessixpaste.app

import androidx.compose.ui.window.WindowState
import com.destroyedteam.nemessixpaste.config.CommonConfigManager
import com.destroyedteam.nemessixpaste.config.DesktopConfigManager
import com.destroyedteam.nemessixpaste.i18n.AbstractGlobalCopywriter
import com.destroyedteam.nemessixpaste.i18n.DesktopCopywriter
import com.destroyedteam.nemessixpaste.presist.OneFilePersist
import com.destroyedteam.nemessixpaste.ui.theme.DesktopThemeDetector
import com.destroyedteam.nemessixpaste.utils.DesktopLocaleUtils
import com.destroyedteam.nemessixpaste.utils.getPlatformUtils
import io.mockk.every
import io.mockk.spyk
import okio.Path.Companion.toOkioPath
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LiveUiConfigTest {
    @Test
    @Suppress("UNCHECKED_CAST")
    fun `external config updates refresh live UI and only dismiss automatic bubbles`() {
        val directory = Files.createTempDirectory("live-ui-config").toFile()
        try {
            val path = directory.resolve("config.json").toOkioPath()
            val config = DesktopConfigManager(OneFilePersist(path), DesktopLocaleUtils)
            config.updateConfig(
                listOf("language", "isFollowSystemTheme", "isDarkTheme", "autoBubbleEnabled"),
                listOf("en", true, false, true),
            )
            val size =
                spyk(DesktopAppSize(getPlatformUtils().platform, config)) {
                    every { getSearchWindowState(any()) } returns WindowState()
                }
            val windows = TestWindowManager(size, MockOS(), lazy { config })
            val common = config as CommonConfigManager
            val theme = DesktopThemeDetector(common)
            val text = object : AbstractGlobalCopywriter(common, ::DesktopCopywriter) {}
            try {
                windows.showSearchWindow(WindowTrigger.SHORTCUT)
                windows.showBubbleWindow(1L, requestFocus = false, autoTriggered = true)
                assertTrue(windows.isBubbleWindowVisible())
                config.updateConfig("autoBubbleEnabled", false)
                assertFalse(windows.autoBubbleEnabled.value)
                assertFalse(windows.isBubbleWindowVisible())
                windows.setAutoBubbleEnabled(true)
                assertTrue(config.config.value.autoBubbleEnabled)
                windows.showBubbleWindow(2L)
                config.updateConfig("autoBubbleEnabled", false)
                assertTrue(windows.isBubbleWindowVisible())

                config.updateConfig("isDarkTheme", true)
                assertTrue(theme.themeConfig.value.isUserInDark)
                assertTrue(theme.themeConfig.value.isFollowSystem)
                config.updateConfig("isFollowSystemTheme", false)
                assertFalse(theme.themeConfig.value.isFollowSystem)
                assertTrue(theme.themeConfig.value.isUserInDark)

                assertEquals("en", text.language())
                config.updateConfig("language", "zh")
                assertEquals("zh", text.language())
                assertEquals(DesktopCopywriter("zh").getText("current_language"), text.getText("current_language"))
            } finally {
                windows.close()
                text.close()
                theme.close()
            }
            config.updateConfig(listOf("language", "autoBubbleEnabled", "isDarkTheme"), listOf("en", true, false))
            assertEquals("zh", text.language())
            assertFalse(windows.autoBubbleEnabled.value)
            assertTrue(theme.themeConfig.value.isUserInDark)
        } finally {
            directory.deleteRecursively()
        }
    }
}
