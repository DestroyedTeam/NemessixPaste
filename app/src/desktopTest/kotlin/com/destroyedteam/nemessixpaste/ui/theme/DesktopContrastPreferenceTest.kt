package com.destroyedteam.nemessixpaste.ui.theme

import androidx.compose.ui.graphics.Color
import com.destroyedteam.nemessixpaste.config.AppConfig
import com.destroyedteam.nemessixpaste.config.CommonConfigManager
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class DesktopContrastPreferenceTest {
    @Test
    fun `native enable palette change and disable never persist new theme settings`() {
        for (follow in listOf(false, true)) {
            for (dark in listOf(false, true)) {
                val config = mockk<AppConfig>()
                every { config.isFollowSystemTheme } returns follow
                every { config.isDarkTheme } returns dark
                val manager = mockk<CommonConfigManager>()
                every { manager.getCurrentConfig() } returns config
                every { manager.config } returns MutableStateFlow(config)
                val source =
                    object : SystemContrastSource {
                        override val palette = MutableStateFlow<SystemContrastPalette?>(null)
                    }
                val detector = DesktopThemeDetector(manager, source)
                val saved = detector.themeConfig.value
                source.palette.value = contrastFixture()
                assertEquals(source.palette.value, detector.systemContrast.value)
                source.palette.value = contrastFixture().copy(highlight = Color.Green)
                assertEquals(Color.Green, detector.systemContrast.value?.highlight)
                source.palette.value = null
                assertNull(detector.systemContrast.value)
                assertEquals(saved, detector.themeConfig.value)
                verify(exactly = 0) { manager.updateConfig(any<List<String>>(), any<List<Any>>()) }
            }
        }
    }
}
