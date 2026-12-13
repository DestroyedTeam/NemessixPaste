package com.destroyedteam.nemessixpaste.syncv4.l1

import com.destroyedteam.nemessixpaste.syncv4.crypto.SyncV4CryptoGateway
import com.destroyedteam.nemessixpaste.utils.DateUtils
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class L1SessionEntry(
    val handle: Long,
    val sessionIdB64: String,
    val peerDeviceId: String,
    val channelGeneration: Long,
    val isInitiator: Boolean,
    val createdAtMs: Long,
    val lastUsedAtMs: Long = createdAtMs,
    val frameCount: Long = 0L,
    val peerActiveKeyEpoch: Long = 0L,
    val peerHeadHashes: List<String> = emptyList(),
    val isWebSocketSession: Boolean = false,
    val httpReusable: Boolean = true,
)

data class PendingL1Handshake(
    val handshakeId: String,
    val handle: Long,
    val channelGeneration: Long,
    val createdAtMs: Long,
)

sealed class L1SessionLookup {
    data class Active(
        val entry: L1SessionEntry,
    ) : L1SessionLookup()

    data object Unknown : L1SessionLookup()

    data class RekeyRequired(
        val peerDeviceId: String,
    ) : L1SessionLookup()
}

/**
 * Thread-safe registry of live Rust `L1Session` handles and pending `Noise_XX` responder
 * handshakes (RFC-004 v2.1 §2.5.1).
 *
 * Security invariants:
 * 1. Mandatory rekey enforcement at `24h` age OR `2^32` frames/requests.
 * 2. Immediate zeroization via `crypto.handleClose(handle)` on peer eviction/revocation,
 *    expiration, replacement, or registry shutdown (zero native handle leaks).
 */
class L1SessionRegistry(
    private val crypto: SyncV4CryptoGateway,
    private val nowMs: () -> Long = { DateUtils.nowEpochMilliseconds() },
    private val onPeerSessionsEvicted: (suspend (peerDeviceId: String, sessionIds: List<String>) -> Unit)? = null,
) {
    private val logger = KotlinLogging.logger {}
    private val mutex = Mutex()

    private val bySessionId = LinkedHashMap<String, L1SessionEntry>()
    private val sessionIdsByPeer = HashMap<String, MutableSet<String>>()
    private val pendingHandshakes = LinkedHashMap<String, PendingL1Handshake>()

    suspend fun register(entry: L1SessionEntry) {
        var replacedHandle: Long? = null
        mutex.withLock {
            val prev = bySessionId.put(entry.sessionIdB64, entry)
            if (prev != null) {
                if (prev.peerDeviceId != entry.peerDeviceId) {
                    sessionIdsByPeer[prev.peerDeviceId]?.remove(prev.sessionIdB64)
                    if (sessionIdsByPeer[prev.peerDeviceId]?.isEmpty() == true) {
                        sessionIdsByPeer.remove(prev.peerDeviceId)
                    }
                }
                if (prev.handle != entry.handle) {
                    replacedHandle = prev.handle
                }
            }
            sessionIdsByPeer.getOrPut(entry.peerDeviceId) { LinkedHashSet() }.add(entry.sessionIdB64)
        }
        replacedHandle?.let { closeHandleQuietly(it) }
    }

    suspend fun lookupForRequest(sessionIdB64: String): L1SessionLookup {
        val now = nowMs()
        var handleToClose: Long? = null
        val result =
            mutex.withLock {
                val entry = bySessionId[sessionIdB64] ?: return@withLock L1SessionLookup.Unknown
                if (isRekeyRequired(entry, now)) {
                    bySessionId.remove(sessionIdB64)
                    sessionIdsByPeer[entry.peerDeviceId]?.remove(sessionIdB64)
                    if (sessionIdsByPeer[entry.peerDeviceId]?.isEmpty() == true) {
                        sessionIdsByPeer.remove(entry.peerDeviceId)
                    }
                    handleToClose = entry.handle
                    L1SessionLookup.RekeyRequired(entry.peerDeviceId)
                } else {
                    L1SessionLookup.Active(entry)
                }
            }
        handleToClose?.let { closeHandleQuietly(it) }
        return result
    }

    suspend fun getActiveForPeer(
        peerDeviceId: String,
        preferredChannelGen: Long? = null,
    ): L1SessionEntry? {
        val now = nowMs()
        val expiredHandles = mutableListOf<Long>()
        val active =
            mutex.withLock {
                val ids = sessionIdsByPeer[peerDeviceId] ?: return@withLock null
                val valid = mutableListOf<L1SessionEntry>()
                val iter = ids.iterator()
                while (iter.hasNext()) {
                    val sid = iter.next()
                    val entry = bySessionId[sid]
                    if (entry == null) {
                        iter.remove()
                    } else if (isRekeyRequired(entry, now)) {
                        iter.remove()
                        bySessionId.remove(sid)
                        expiredHandles.add(entry.handle)
                    } else {
                        valid.add(entry)
                    }
                }
                if (ids.isEmpty()) {
                    sessionIdsByPeer.remove(peerDeviceId)
                }
                val reusable = valid.filter { it.httpReusable }
                if (preferredChannelGen != null) {
                    reusable
                        .filter { it.channelGeneration == preferredChannelGen }
                        .maxByOrNull { it.createdAtMs }
                } else {
                    reusable.maxWithOrNull(
                        compareBy<L1SessionEntry> { it.channelGeneration }
                            .thenBy { it.createdAtMs },
                    )
                }
            }
        expiredHandles.forEach { closeHandleQuietly(it) }
        return active
    }

    suspend fun recordFrameUse(
        sessionIdB64: String,
        delta: Long = 1L,
    ): Boolean {
        val now = nowMs()
        var handleToClose: Long? = null
        val stillValid =
            mutex.withLock {
                val entry = bySessionId[sessionIdB64] ?: return@withLock false
                val updated =
                    entry.copy(
                        frameCount = entry.frameCount + delta,
                        lastUsedAtMs = now,
                    )
                if (isRekeyRequired(updated, now)) {
                    bySessionId.remove(sessionIdB64)
                    sessionIdsByPeer[entry.peerDeviceId]?.remove(sessionIdB64)
                    if (sessionIdsByPeer[entry.peerDeviceId]?.isEmpty() == true) {
                        sessionIdsByPeer.remove(entry.peerDeviceId)
                    }
                    handleToClose = updated.handle
                    false
                } else {
                    bySessionId[sessionIdB64] = updated
                    true
                }
            }
        handleToClose?.let { closeHandleQuietly(it) }
        return stillValid
    }

    suspend fun markHttpReusable(sessionIdB64: String) {
        mutex.withLock {
            val entry = bySessionId[sessionIdB64] ?: return@withLock
            if (!entry.httpReusable) {
                bySessionId[sessionIdB64] = entry.copy(httpReusable = true)
            }
        }
    }

    /**
     * Removes a stale HTTP-only session (closing its native handle), or detaches a live
     * WebSocket-owned session from HTTP reuse without destroying its active WS native handle.
     */
    suspend fun detachOrRemoveHttpSession(sessionIdB64: String): Boolean {
        val removed =
            mutex.withLock {
                val entry = bySessionId[sessionIdB64] ?: return@withLock null
                if (entry.isWebSocketSession) {
                    bySessionId[sessionIdB64] = entry.copy(httpReusable = false)
                    return@withLock null
                }
                bySessionId.remove(sessionIdB64)
                sessionIdsByPeer[entry.peerDeviceId]?.remove(sessionIdB64)
                if (sessionIdsByPeer[entry.peerDeviceId]?.isEmpty() == true) {
                    sessionIdsByPeer.remove(entry.peerDeviceId)
                }
                entry
            } ?: return false
        closeHandleQuietly(removed.handle)
        return true
    }

    /**
     * Atomically removes [sessionIdB64] and closes its native Rust handle at most once.
     * Idempotent and safe when invoked concurrently from WebSocket `finally` teardown and
     * L1 HTTP dead-handle (`unknown sync handle`) retry recovery.
     */
    suspend fun removeSession(sessionIdB64: String): Boolean {
        val removed =
            mutex.withLock {
                val entry = bySessionId.remove(sessionIdB64) ?: return@withLock null
                sessionIdsByPeer[entry.peerDeviceId]?.remove(sessionIdB64)
                if (sessionIdsByPeer[entry.peerDeviceId]?.isEmpty() == true) {
                    sessionIdsByPeer.remove(entry.peerDeviceId)
                }
                entry
            } ?: return false
        closeHandleQuietly(removed.handle)
        return true
    }

    /**
     * Immediately evicts ALL L1 Noise_XX sessions for [peerDeviceId] and zeroizes their native
     * Rust handles (called immediately on member revocation / replacement).
     */
    suspend fun evictPeer(peerDeviceId: String): Int {
        val evicted =
            mutex.withLock {
                val ids = sessionIdsByPeer.remove(peerDeviceId)?.toList().orEmpty()
                ids.mapNotNull { sid -> bySessionId.remove(sid) }
            }
        evicted.forEach { entry ->
            closeHandleQuietly(entry.handle)
        }
        if (evicted.isNotEmpty()) {
            runCatching {
                onPeerSessionsEvicted?.invoke(peerDeviceId, evicted.map { it.sessionIdB64 })
            }.onFailure {
                logger.warn(it) { "onPeerSessionsEvicted callback failed for $peerDeviceId" }
            }
        }
        return evicted.size
    }

    suspend fun evictPeerGeneration(
        peerDeviceId: String,
        channelGeneration: Long,
    ): Int {
        val evicted =
            mutex.withLock {
                val ids = sessionIdsByPeer[peerDeviceId] ?: return@withLock emptyList()
                val matched = mutableListOf<L1SessionEntry>()
                val iter = ids.iterator()
                while (iter.hasNext()) {
                    val sid = iter.next()
                    val entry = bySessionId[sid]
                    if (entry != null && entry.channelGeneration == channelGeneration) {
                        iter.remove()
                        bySessionId.remove(sid)
                        matched.add(entry)
                    }
                }
                if (ids.isEmpty()) {
                    sessionIdsByPeer.remove(peerDeviceId)
                }
                matched
            }
        evicted.forEach { closeHandleQuietly(it.handle) }
        return evicted.size
    }

    suspend fun registerPendingHandshake(
        handshakeId: String,
        handle: Long,
        channelGeneration: Long,
    ) {
        val now = nowMs()
        val staleHandles = mutableListOf<Long>()
        mutex.withLock {
            val iter = pendingHandshakes.entries.iterator()
            while (iter.hasNext()) {
                val entry = iter.next()
                if (now - entry.value.createdAtMs > PENDING_HANDSHAKE_TTL_MS) {
                    staleHandles.add(entry.value.handle)
                    iter.remove()
                }
            }
            while (pendingHandshakes.size >= MAX_PENDING_HANDSHAKES) {
                val oldestKey = pendingHandshakes.keys.firstOrNull() ?: break
                pendingHandshakes.remove(oldestKey)?.let { staleHandles.add(it.handle) }
            }
            pendingHandshakes
                .put(
                    handshakeId,
                    PendingL1Handshake(
                        handshakeId = handshakeId,
                        handle = handle,
                        channelGeneration = channelGeneration,
                        createdAtMs = now,
                    ),
                )?.let { overwritten ->
                    staleHandles.add(overwritten.handle)
                }
        }
        staleHandles.forEach { closeHandleQuietly(it) }
    }

    suspend fun takePendingHandshake(handshakeId: String): PendingL1Handshake? {
        val now = nowMs()
        var expiredHandle: Long? = null
        val handshake =
            mutex.withLock {
                val pending = pendingHandshakes.remove(handshakeId) ?: return@withLock null
                if (now - pending.createdAtMs > PENDING_HANDSHAKE_TTL_MS) {
                    expiredHandle = pending.handle
                    null
                } else {
                    pending
                }
            }
        expiredHandle?.let { closeHandleQuietly(it) }
        return handshake
    }

    suspend fun activeSessionCount(): Int = mutex.withLock { bySessionId.size }

    suspend fun closeAll() {
        val allHandles =
            mutex.withLock {
                val handles = mutableListOf<Long>()
                bySessionId.values.forEach { handles.add(it.handle) }
                pendingHandshakes.values.forEach { handles.add(it.handle) }
                bySessionId.clear()
                sessionIdsByPeer.clear()
                pendingHandshakes.clear()
                handles
            }
        allHandles.forEach { closeHandleQuietly(it) }
    }

    private fun isRekeyRequired(
        entry: L1SessionEntry,
        now: Long,
    ): Boolean = now - entry.createdAtMs >= MAX_SESSION_AGE_MS || entry.frameCount >= MAX_FRAME_COUNT

    private fun closeHandleQuietly(handle: Long) {
        crypto.handleClose(handle).onFailure { err ->
            logger.debug(err) { "Failed to close L1 native handle=$handle" }
        }
    }

    companion object {
        const val MAX_SESSION_AGE_MS: Long = 24L * 60L * 60L * 1_000L
        const val MAX_FRAME_COUNT: Long = 1L shl 32
        const val PENDING_HANDSHAKE_TTL_MS: Long = 30_000L
        const val MAX_PENDING_HANDSHAKES: Int = 256
    }
}
