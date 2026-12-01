package com.destroyedteam.nemessixpaste.platform.windows

internal data class WindowsInputWindowIdentity(
    val window: Long,
    val threadId: Int,
    val processId: Int,
) {
    val isValid: Boolean
        get() = window != 0L && threadId > 0 && processId > 0
}

internal data class WindowsForegroundFocusObservation(
    val foreground: WindowsInputWindowIdentity,
    val activeWindow: Long,
    val focus: WindowsInputWindowIdentity?,
    val focusRoot: Long,
    val focusRootOwner: Long,
    val hasMenu: Boolean,
)

/** Only the foreground's actual, independently owned focus child is an additional queue candidate. */
internal fun windowsFocusedChildThreadCandidate(
    callerThreadId: Int,
    callerProcessId: Int,
    targetThreadId: Int,
    observation: WindowsForegroundFocusObservation?,
): Int? {
    if (callerThreadId <= 0 || callerProcessId <= 0 || targetThreadId <= 0) return null
    val foreground = observation?.foreground?.takeIf { it.isValid } ?: return null
    val focus = observation.focus?.takeIf { it.isValid } ?: return null
    if (foreground.processId == callerProcessId || focus.processId == callerProcessId) return null
    if (observation.hasMenu || observation.activeWindow != foreground.window) return null
    if (focus.window == foreground.window) return null
    if (observation.focusRoot != foreground.window || observation.focusRootOwner != foreground.window) return null
    return focus.threadId.takeUnless {
        it == callerThreadId || it == targetThreadId || it == foreground.threadId
    }
}

/**
 * Two bounded observations plus a final foreground identity check reject stale/foreign focus handles.
 * This is a conservative stability check, not an atomic Win32 snapshot. Never enumerate descendants
 * or infer the input owner from a window class. The legacy frame/target route remains the fallback.
 */
internal fun windowsForegroundInputTargets(
    callerThreadId: Int,
    callerProcessId: Int,
    targetThreadId: Int,
    foregroundThreadId: Int,
    before: WindowsForegroundFocusObservation?,
    after: WindowsForegroundFocusObservation?,
    currentForeground: WindowsInputWindowIdentity?,
): List<Int> {
    if (callerThreadId <= 0) return emptyList()
    val focusedChildThread =
        windowsFocusedChildThreadCandidate(callerThreadId, callerProcessId, targetThreadId, before)?.takeIf {
            before == after &&
                before?.foreground == currentForeground &&
                currentForeground?.threadId == foregroundThreadId
        }
    // Add the validated child first. If that attachment is denied, the existing two edges still run.
    return listOfNotNull(focusedChildThread, foregroundThreadId, targetThreadId)
        .distinct()
        .filter { it > 0 && it != callerThreadId }
}

/** One activation attempt; never attach a thread to itself or leave shared queues behind. */
internal fun <T> withWindowsInputAttachment(
    callerThreadId: Int,
    targetThreadIds: List<Int>,
    attach: (Int, Int, Boolean) -> Boolean,
    action: () -> T,
): T {
    val attached = mutableListOf<Int>()
    var operationFailure: Throwable? = null
    try {
        targetThreadIds.distinct().filter { it > 0 && it != callerThreadId }.forEach { target ->
            if (attach(callerThreadId, target, true)) attached.add(target)
        }
        return action()
    } catch (failure: Throwable) {
        operationFailure = failure
        throw failure
    } finally {
        var cleanupFailure: Throwable? = null
        attached.asReversed().forEach { target ->
            try {
                attach(callerThreadId, target, false)
            } catch (failure: Throwable) {
                // One broken detach must not strand the other successful edges or hide the cause.
                val primary = operationFailure ?: cleanupFailure
                if (primary == null) {
                    cleanupFailure = failure
                } else if (primary !== failure) {
                    primary.addSuppressed(failure)
                }
            }
        }
        if (operationFailure == null) cleanupFailure?.let { throw it }
    }
}
