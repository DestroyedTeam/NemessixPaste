package com.destroyedteam.nemessixpaste.app

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive

internal const val DEFAULT_LINUX_FOCUS_MAX_ATTEMPTS: Int = 4
internal const val DEFAULT_LINUX_FOCUS_RETRY_INTERVAL_CHECKS: Int = 4

/**
 * Wait for the visible AWT peer, then confirm focus rather than treating an
 * EWMH activation message as an acknowledgement. All callbacks run on the
 * caller's dispatcher (AWT in production). No input-injection permission is
 * involved: navigating/dismissing our own window is ordinary local input.
 *
 * If the window stays showing and belongs to the same active presentation but
 * focus has not yet transferred (e.g. X11/XWayland WM delay or hotkey release
 * race), retries activation up to [maxActivationAttempts] times spaced by
 * [retryIntervalChecks] poll intervals so transient races recover without
 * endlessly fighting user focus changes.
 */
internal suspend fun <T : Any> awaitLinuxWindowFocus(
    isCurrent: () -> Boolean,
    acquireReadyWindow: () -> T?,
    isFocused: (T) -> Boolean,
    requestFocus: (T) -> Unit,
    checks: Int = 41,
    pollMillis: Long = 25,
    maxActivationAttempts: Int = DEFAULT_LINUX_FOCUS_MAX_ATTEMPTS,
    retryIntervalChecks: Int = DEFAULT_LINUX_FOCUS_RETRY_INTERVAL_CHECKS,
): Boolean {
    val boundedMaxAttempts = maxActivationAttempts.coerceAtLeast(1)
    val boundedRetryInterval = retryIntervalChecks.coerceAtLeast(1)
    var target: T? = null
    var attempts = 0
    var ticksSinceLastAttempt = 0
    repeat(checks) { check ->
        currentCoroutineContext().ensureActive()
        if (!isCurrent()) return false
        val readyWindow = acquireReadyWindow()
        // A disappeared/replaced peer belongs to a different presentation.
        // Never raise it later in response to this retired request.
        if (target != null && readyWindow !== target) return false
        if (readyWindow != null) {
            if (isFocused(readyWindow)) return true
            val shouldAttempt =
                if (target == null) {
                    target = readyWindow
                    true
                } else {
                    ticksSinceLastAttempt++
                    attempts < boundedMaxAttempts && ticksSinceLastAttempt >= boundedRetryInterval
                }
            if (shouldAttempt) {
                attempts++
                ticksSinceLastAttempt = 0
                requestFocus(readyWindow)
                if (!isCurrent()) return false
                if (isFocused(readyWindow)) return true
            }
        }
        if (check < checks - 1) delay(pollMillis)
    }
    return false
}

internal fun linuxActivationTimestamp(
    trigger: WindowTrigger,
    isWayland: Boolean,
    nativeEventTime: Long?,
): Long? {
    // Neither Wayland GlobalShortcuts nor JNativeHook's NativeInputEvent.when
    // (JVM wall-clock System.currentTimeMillis() epoch ms) uses the X11 server
    // uptime Time clock. Passing epoch milliseconds to _NET_ACTIVE_WINDOW causes
    // X11 window managers to reject activation as out-of-range/stale, so always
    // use null (mapped to X11.CurrentTime = 0L) and let the WM apply its own clock.
    @Suppress("UNUSED_VARIABLE")
    val ignored = Triple(trigger, isWayland, nativeEventTime)
    return null
}

/**
 * Resolves a valid X11 window handle for a ComposeWindow, preferring the live
 * AWT peer XID when displayable so window recreation or peer remapping never
 * reuses a stale cached handle, and refreshing via title lookup when needed.
 */
internal fun <W : Any> resolveLinuxX11Window(
    isPeerDisplayable: Boolean,
    cachedWindow: W?,
    forceRefresh: Boolean = false,
    resolveLivePeerWindow: () -> W?,
    findWindowByTitle: () -> W?,
): W? {
    if (isPeerDisplayable) {
        resolveLivePeerWindow()?.let { return it }
    }
    if (!forceRefresh && cachedWindow != null) {
        return cachedWindow
    }
    return findWindowByTitle()
}
