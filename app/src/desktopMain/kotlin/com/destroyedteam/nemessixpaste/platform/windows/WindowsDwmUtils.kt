package com.destroyedteam.nemessixpaste.platform.windows

import com.destroyedteam.nemessixpaste.platform.windows.api.Dwmapi
import com.destroyedteam.nemessixpaste.platform.windows.api.User32
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.platform.win32.WinDef
import com.sun.jna.platform.win32.WinUser
import java.awt.Window

internal const val WS_EX_TOOLWINDOW = 0x00000080
internal const val WS_EX_NOACTIVATE = 0x08000000

/**
 * Pure extended-style bitmask transition for passive vs. interactive Windows floating inspector
 * windows. Setting [WS_EX_NOACTIVATE] keeps auto-triggered bubbles from stealing foreground focus,
 * while clearing it restores normal click-to-focus and keyboard input without disturbing
 * [WS_EX_TOOLWINDOW] or other extended window styles.
 */
internal fun updateWindowsNoActivateExStyle(
    currentExStyle: Int,
    noActivate: Boolean,
): Int =
    if (noActivate) {
        currentExStyle or WS_EX_NOACTIVATE
    } else {
        currentExStyle and WS_EX_NOACTIVATE.inv()
    }

/**
 * Updates `GWL_EXSTYLE` on [window] so passive Windows bubbles neither appear on the taskbar
 * ([WS_EX_TOOLWINDOW]) nor steal foreground activation ([WS_EX_NOACTIVATE]), while interactive
 * bubbles clear [WS_EX_NOACTIVATE] to accept keyboard focus.
 */
internal fun applyWindowsBubbleNoActivate(
    window: Window,
    noActivate: Boolean,
) {
    runCatching {
        val pointer = Native.getWindowPointer(window) ?: return
        val hwnd = WinDef.HWND(pointer)
        val currentExStyle = User32.INSTANCE.GetWindowLong(hwnd, WinUser.GWL_EXSTYLE)
        val updatedExStyle =
            updateWindowsNoActivateExStyle(
                currentExStyle = currentExStyle or WS_EX_TOOLWINDOW,
                noActivate = noActivate,
            )
        if (updatedExStyle != currentExStyle) {
            User32.INSTANCE.SetWindowLong(hwnd, WinUser.GWL_EXSTYLE, updatedExStyle)
        }
    }
}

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
        val pointer = Native.getWindowPointer(window) ?: return
        val hwnd = WinDef.HWND(pointer)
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
