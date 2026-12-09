package com.destroyedteam.nemessixpaste.syncv4.dedup

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.time.TimeSource

private val monotonicOrigin = TimeSource.Monotonic.markNow()

/**
 * RFC-004 v2.1 §3.3.2 Layer 2: Single-consume causal echo window (closing AG-008 & R2-AG-07).
 *
 * Priority order:
 * 1. Primary path (zero false kills): OS native self-write marker (`isNemessixPaste` /
 *    `WindowsPastePublication` / X11 `LocalOnlyFlavor`) identifies our own write directly.
 * 2. Stripped-marker fallback (e.g. Wayland/VM stripping custom flavors): when a remote
 *    event is written to the local clipboard, a `RecentRemoteClipboardWrite` token is
 *    registered for [ECHO_WINDOW_MS] (2,500ms), covering ALL paste types including
 *    `isFile()` and `LOADING` state as well as cross-OS re-encoded images via
 *    `canonicalImageSha256`.
 * 3. The FIRST matching fallback capture consumes the token (`consumedOnce = true`) and
 *    is suppressed as a clipboard echo. Any subsequent manual re-copy of identical content
 *    passes through with a fresh `eventId` and syncs normally.
 */
class CausalEchoGuard(
    private val monoClockMs: () -> Long = { monotonicOrigin.elapsedNow().inWholeMilliseconds },
    private val echoWindowMs: Long = DEFAULT_ECHO_WINDOW_MS,
) {
    data class RecentRemoteClipboardWrite(
        val remoteEventId: String,
        val pasteType: Int,
        val contentSha256: String,
        val canonicalImageSha256: String?,
        val recordedAtMonoMs: Long,
        var consumedOnce: Boolean = false,
    )

    private val mutex = Mutex()
    private val entries = ArrayDeque<RecentRemoteClipboardWrite>()

    suspend fun recordRemoteClipboardWrite(
        remoteEventId: String,
        pasteType: Int,
        contentSha256: String,
        canonicalImageSha256: String? = null,
    ) {
        val now = monoClockMs()
        mutex.withLock {
            pruneLocked(now)
            entries.addLast(
                RecentRemoteClipboardWrite(
                    remoteEventId = remoteEventId,
                    pasteType = pasteType,
                    contentSha256 = contentSha256,
                    canonicalImageSha256 = canonicalImageSha256,
                    recordedAtMonoMs = now,
                    consumedOnce = false,
                ),
            )
            while (entries.size > MAX_RECENT_ENTRIES) {
                entries.removeFirst()
            }
        }
    }

    /**
     * Evaluates a local clipboard capture.
     *
     * @param hasOsNativeSelfWriteMarker true if OS native self-write marker was present on the clipboard.
     * @return true if this capture MUST be suppressed as a remote-write echo; false if it is a
     *         genuine local user copy that should be stored and synced.
     */
    suspend fun shouldSuppressAsEcho(
        hasOsNativeSelfWriteMarker: Boolean,
        pasteType: Int,
        contentSha256: String,
        canonicalImageSha256: String? = null,
    ): Boolean {
        if (hasOsNativeSelfWriteMarker) {
            return true
        }
        val now = monoClockMs()
        return mutex.withLock {
            pruneLocked(now)
            val match =
                entries.lastOrNull { entry ->
                    !entry.consumedOnce &&
                        matchesPayload(entry, pasteType, contentSha256, canonicalImageSha256)
                }
            if (match != null) {
                match.consumedOnce = true
                true
            } else {
                false
            }
        }
    }

    suspend fun clear() {
        mutex.withLock {
            entries.clear()
        }
    }

    private fun pruneLocked(nowMonoMs: Long) {
        while (entries.isNotEmpty() && nowMonoMs - entries.first().recordedAtMonoMs > echoWindowMs) {
            entries.removeFirst()
        }
    }

    private fun matchesPayload(
        entry: RecentRemoteClipboardWrite,
        pasteType: Int,
        contentSha256: String,
        canonicalImageSha256: String?,
    ): Boolean {
        if (entry.contentSha256.isNotEmpty() && entry.contentSha256 == contentSha256) {
            return true
        }
        if (entry.canonicalImageSha256 != null &&
            canonicalImageSha256 != null &&
            entry.canonicalImageSha256 == canonicalImageSha256
        ) {
            return true
        }
        return false
    }

    companion object {
        const val DEFAULT_ECHO_WINDOW_MS = 2_500L
        private const val MAX_RECENT_ENTRIES = 64
    }
}
