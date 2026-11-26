package com.destroyedteam.nemessixpaste.app

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import java.awt.Component
import java.awt.Container
import java.awt.Window
import javax.swing.SwingUtilities

/** A focused frame does not receive the Compose canvas's key events. */
internal fun isWindowsRecallContentFocusOwner(
    window: Container,
    owner: Component?,
): Boolean =
    owner != null &&
        owner !== window &&
        owner.isShowing &&
        owner.isEnabled &&
        owner.isFocusable &&
        SwingUtilities.isDescendingFrom(owner, window)

internal fun windowsRecallContentFocusTarget(window: Window): Component? =
    sequenceOf(
        window.mostRecentFocusOwner,
        window.focusTraversalPolicy?.getDefaultComponent(window),
    ).firstOrNull { isWindowsRecallContentFocusOwner(window, it) }

/** A dispatched Win32 activation is not an AWT keyboard-focus acknowledgement. */
internal suspend fun <T : Any> awaitWindowsRecallFocus(
    isCurrent: () -> Boolean,
    acquireReadyWindow: () -> T?,
    isFocused: (T) -> Boolean,
    requestFocus: (T) -> Unit,
    checks: Int = 41,
    pollMillis: Long = 25,
): Boolean {
    var target: T? = null
    repeat(checks) { check ->
        currentCoroutineContext().ensureActive()
        if (!isCurrent()) return false
        val window = acquireReadyWindow()
        if (target != null && window !== target) return false
        if (window != null) {
            if (isFocused(window)) return true
            if (target == null) {
                target = window
                requestFocus(window)
                if (!isCurrent()) return false
                if (isFocused(window)) return true
            }
        }
        // A single request, never a retry loop that steals focus from another app.
        if (check < checks - 1) delay(pollMillis)
    }
    return false
}
