package com.destroyedteam.nemessixpaste.platform.windows

import com.destroyedteam.nemessixpaste.platform.windows.api.User32
import com.sun.jna.platform.win32.WinDef.HWND
import com.sun.jna.ptr.IntByReference

/** Notification surfaces are launch controls, never the user's paste destination. */
internal fun isWindowsNotificationSurface(className: String): Boolean =
    className == "Shell_TrayWnd" ||
        className == "Shell_SecondaryTrayWnd" ||
        className == "NotifyIconOverflowWindow" ||
        className == "TopLevelWindowForOverflowXamlIsland"

/** HWND alone can be recycled. Capture the native identity before showing any app window. */
internal data class WindowsPasteTarget(
    val hwnd: HWND,
    val processId: Int,
    val threadId: Int,
) {
    fun isValid(): Boolean = capture(hwnd) == this

    companion object {
        fun capture(hwnd: HWND?): WindowsPasteTarget? {
            val api = User32.INSTANCE
            if (hwnd == null || !api.IsWindow(hwnd) || !api.IsWindowVisible(hwnd)) return null
            val processId = IntByReference()
            val threadId = api.GetWindowThreadProcessId(hwnd, processId)
            return if (threadId > 0 && processId.value > 0) {
                WindowsPasteTarget(hwnd, processId.value, threadId)
            } else {
                null
            }
        }
    }
}

/** Never turn a focus failure or a retired target into a paste into the desktop/another app. */
internal fun <T : Any> pasteToWindowsTarget(
    target: T?,
    isValid: (T) -> Boolean,
    restore: (T?) -> Boolean,
    isForeground: (T) -> Boolean,
    paste: () -> Unit,
): Boolean {
    val validTarget = target?.takeIf(isValid)
    val restored = restore(validTarget)
    if (validTarget == null || !restored || !isValid(validTarget) || !isForeground(validTarget)) return false
    paste()
    return true
}
