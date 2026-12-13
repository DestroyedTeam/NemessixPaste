package com.destroyedteam.nemessixpaste.ui.theme

import com.destroyedteam.nemessixpaste.config.AppConfig
import com.destroyedteam.nemessixpaste.config.CommonConfigManager
import com.destroyedteam.nemessixpaste.platform.Platform
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class LinuxSystemThemeMonitorTest {

    @Test
    fun `resolvePortalDarkTheme interprets XDG portal color-scheme and gtk-theme fallback`() {
        assertEquals(true, resolvePortalDarkTheme(1L))
        assertEquals(true, resolvePortalDarkTheme(1, gtkThemeName = "Adwaita"))
        assertEquals(false, resolvePortalDarkTheme(2L, gtkThemeName = "Adwaita-dark"))
        assertEquals(false, resolvePortalDarkTheme(0L, gtkThemeName = "Adwaita"))
        assertEquals(true, resolvePortalDarkTheme(0L, gtkThemeName = "Adwaita-dark"))
        assertEquals(true, resolvePortalDarkTheme(0L, gtkThemeName = "Yaru-Dark"))
        assertEquals(false, resolvePortalDarkTheme(0L, gtkThemeName = null))
        assertNull(resolvePortalDarkTheme(null, gtkThemeName = "Adwaita-dark"))
        assertNull(resolvePortalDarkTheme(99L))
        assertNull(resolvePortalDarkTheme("prefer-dark"))
    }

    @Test
    fun `createDesktopSystemDarkSource only activates on Linux`() {
        var called = false
        val fakeSource =
            object : SystemDarkSource {
                override val isDark = MutableStateFlow<Boolean?>(true)
            }

        val macSource =
            createDesktopSystemDarkSource(Platform(Platform.MACOS, "15", 64, "arm64")) {
                called = true
                fakeSource
            }
        assertSame(NoSystemDarkSource, macSource)
        assertFalse(called)

        val winSource =
            createDesktopSystemDarkSource(Platform(Platform.WINDOWS, "11", 64, "amd64")) {
                called = true
                fakeSource
            }
        assertSame(NoSystemDarkSource, winSource)
        assertFalse(called)

        val linuxSource =
            createDesktopSystemDarkSource(Platform(Platform.LINUX, "6.12", 64, "aarch64")) {
                called = true
                fakeSource
            }
        assertSame(fakeSource, linuxSource)
        assertTrue(called)
    }

    @Test
    fun `DesktopThemeDetector exposes platform dark override flow`() {
        val appConfig = mockk<AppConfig>()
        every { appConfig.isFollowSystemTheme } returns true
        every { appConfig.isDarkTheme } returns false
        val configManager = mockk<CommonConfigManager>()
        every { configManager.getCurrentConfig() } returns appConfig
        every { configManager.config } returns MutableStateFlow(appConfig)

        val darkFlow = MutableStateFlow<Boolean?>(null)
        val source =
            object : SystemDarkSource {
                override val isDark = darkFlow
            }
        val detector = DesktopThemeDetector(configManager, darkSource = source)
        assertNull(detector.systemDarkOverride.value)

        darkFlow.value = true
        assertEquals(true, detector.systemDarkOverride.value)

        darkFlow.value = false
        assertEquals(false, detector.systemDarkOverride.value)
    }
}
