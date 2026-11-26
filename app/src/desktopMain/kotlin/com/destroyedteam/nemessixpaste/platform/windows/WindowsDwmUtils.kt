package com.destroyedteam.nemessixpaste.platform.windows

import com.destroyedteam.nemessixpaste.platform.windows.api.Dwmapi
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.platform.win32.WinDef
import java.awt.Window

/**
 * Applies Windows 11 native DWM rounded corners and light/dark frame chrome on an opaque AWT
 * window. Keeping Windows windows opaque avoids the Skiko OpenGL/software transparent-surface
 * blanking bug while preserving hardware anti-aliased 8dp corners and native drop shadow.
 */
internal fun applyWindowsDwmWindowChrome(
    window: Window,
    isDark: Boolean,
    cornerPreference: Int = Dwmapi.DWMWCP_ROUND,
) {
    runCatching {
        val hwnd = WinDef.HWND(Native.getWindowPointer(window))
        val corner = Memory(4).apply { setInt(0, cornerPreference) }
        Dwmapi.INSTANCE.DwmSetWindowAttribute(
            hwnd,
            Dwmapi.DWMWA_WINDOW_CORNER_PREFERENCE,
            corner,
            4,
        )
        val darkMode = Memory(4).apply { setInt(0, if (isDark) 1 else 0) }
        Dwmapi.INSTANCE.DwmSetWindowAttribute(
            hwnd,
            Dwmapi.DWMWA_USE_IMMERSIVE_DARK_MODE,
            darkMode,
            4,
        )
    }
}
