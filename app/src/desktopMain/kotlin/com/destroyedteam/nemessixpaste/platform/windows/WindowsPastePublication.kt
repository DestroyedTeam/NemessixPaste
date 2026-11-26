package com.destroyedteam.nemessixpaste.platform.windows

import com.destroyedteam.nemessixpaste.paste.PasteboardCommit
import java.util.concurrent.atomic.AtomicLong

/** One coordinator for service writes, including Copy and remote writes. Never acquired by EDT. */
internal class WindowsPastePublication {
    private val lock = Any()
    private var nonce: ByteArray? = null

    fun <T> exclusive(action: () -> T): T = synchronized(lock, action)

    fun recordWrite(value: ByteArray?) {
        check(Thread.holdsLock(lock))
        nonce = value?.copyOf()
    }

    fun writeNonce(): ByteArray? {
        check(Thread.holdsLock(lock))
        return nonce?.copyOf()
    }

    companion object {
        val shared = WindowsPastePublication()
    }
}

internal class WindowsPasteOwner {
    private val serial = AtomicLong()

    fun claim(): Long = serial.incrementAndGet()

    fun isCurrent(operation: Long): Boolean = serial.get() == operation
}

/**
 * Production/DAO may suspend; only the commit callback can inject, exactly once per item.
 * A post-commit DAO failure cannot turn an already injected paste into a retry. Dispatch means
 * native enqueue, not an acknowledgement that the target application consumed the clipboard.
 */
internal suspend fun runWindowsPasteSequence(
    size: Int,
    isCurrent: (afterFirstDispatch: Boolean) -> Boolean,
    prepare: suspend (Int, PasteboardCommit) -> Boolean,
    publishAndDispatch: (Int, () -> Unit) -> Boolean,
    betweenItems: suspend () -> Unit,
    finish: (dispatchedAny: Boolean) -> Unit,
) {
    var dispatchedAny = false
    try {
        for (index in 0 until size) {
            if (index > 0) betweenItems()
            if (!isCurrent(dispatchedAny)) break
            var attempted = false
            var dispatched = false
            val commit =
                PasteboardCommit { publication ->
                    if (attempted || !isCurrent(dispatchedAny)) {
                        false
                    } else {
                        attempted = true
                        dispatched = publishAndDispatch(index, publication)
                        dispatchedAny = dispatchedAny || dispatched
                        dispatched
                    }
                }
            prepare(index, commit)
            // success(null), missing commit, rejected/stale publication and partial enqueue all stop.
            if (!dispatched) break
        }
    } finally {
        finish(dispatchedAny)
    }
}

/** Re-check identity/ownership after native focus restoration, not just before slow preparation. */
internal fun publishAndDispatchWindowsPaste(
    isCurrent: () -> Boolean,
    publish: () -> Unit,
    ownsClipboard: () -> Boolean,
    restore: () -> Boolean,
    isTargetForeground: () -> Boolean,
    dispatch: () -> Boolean,
): Boolean {
    if (!isCurrent()) return false
    publish()
    if (!isCurrent() || !ownsClipboard() || !isCurrent()) return false
    if (!restore()) return false
    if (!isCurrent() || !ownsClipboard() || !isCurrent() || !isTargetForeground()) return false
    return dispatch()
}

internal fun windowsPasteInputComplete(
    requested: Int,
    pressed: Int,
    released: Int,
): Boolean = requested > 0 && pressed == requested && released == requested
