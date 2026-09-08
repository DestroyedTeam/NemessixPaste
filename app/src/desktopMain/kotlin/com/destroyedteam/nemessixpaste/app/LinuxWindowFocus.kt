package com.destroyedteam.nemessixpaste.app

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive

/**
 * Wait for the visible AWT peer, then confirm focus rather than treating an
 * EWMH activation message as an acknowledgement. All callbacks run on the
 * caller's dispatcher (AWT in production). No input-injection permission is
 * involved: navigating/dismissing our own window is ordinary local input.
 */
internal suspend fun <T : Any> awaitLinuxWindowFocus(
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
        val readyWindow = acquireReadyWindow()
        // A disappeared/replaced peer belongs to a different presentation.
        // Never raise it later in response to this retired request.
        if (target != null && readyWindow !== target) return false
        if (readyWindow != null) {
            if (isFocused(readyWindow)) return true
            if (target == null) {
                target = readyWindow
                requestFocus(readyWindow)
                if (!isCurrent()) return false
                if (isFocused(readyWindow)) return true
            }
        }
        // Only one activation request, not repeated focus stealing while the
        // user may be moving to another application or a portal dialog.
        if (check < checks - 1) delay(pollMillis)
    }
    return false
}

internal fun linuxActivationTimestamp(
    trigger: WindowTrigger,
    isWayland: Boolean,
    nativeEventTime: Long?,
): Long? =
    // GlobalShortcuts timestamps have an undefined base; they are not X server
    // timestamps. CurrentTime lets the window manager use its own clock for
    // this XWayland request instead of rejecting an unrelated/stale timestamp.
    if (trigger == WindowTrigger.SHORTCUT && !isWayland) nativeEventTime else null
