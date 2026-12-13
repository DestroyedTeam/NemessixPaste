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

/**
 * A dispatched Win32 activation is not an AWT keyboard-focus acknowledgement.
 *
 * When invoked from a Windows global hotkey (especially `Win+...` / `Alt+...`), the initial
 * foreground request can collide with Windows Foreground Lock or modifier-key release handoff.
 * Retry focus activation at a bounded cadence ([retryIntervalChecks] * [pollMillis], capped at
 * [maxFocusAttempts]) while the same presentation remains active and unfocused.
 */
internal suspend fun <T : Any> awaitWindowsRecallFocus(
    isCurrent: () -> Boolean,
    acquireReadyWindow: () -> T?,
    isFocused: (T) -> Boolean,
    requestFocus: (T) -> Unit,
    checks: Int = 41,
    pollMillis: Long = 25,
    maxFocusAttempts: Int = 6,
    retryIntervalChecks: Int = 3,
): Boolean {
    require(maxFocusAttempts >= 1) { "maxFocusAttempts must be >= 1" }
    require(retryIntervalChecks >= 1) { "retryIntervalChecks must be >= 1" }
    var target: T? = null
    var attempts = 0
    var lastAttemptCheck = -retryIntervalChecks
    repeat(checks) { check ->
        currentCoroutineContext().ensureActive()
        if (!isCurrent()) return false
        val window = acquireReadyWindow()
        if (target != null && window !== target) return false
        if (window != null) {
            if (isFocused(window)) return true
            val dueForAttempt =
                attempts == 0 ||
                    (attempts < maxFocusAttempts && check - lastAttemptCheck >= retryIntervalChecks)
            if (dueForAttempt) {
                target = window
                attempts++
                lastAttemptCheck = check
                requestFocus(window)
                if (!isCurrent()) return false
                if (isFocused(window)) return true
            }
        }
        if (check < checks - 1) delay(pollMillis)
    }
    return false
}
