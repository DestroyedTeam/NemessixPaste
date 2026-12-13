package com.destroyedteam.nemessixpaste.net.ws

import com.destroyedteam.nemessixpaste.db.syncgroup.GroupMemberRecord
import com.destroyedteam.nemessixpaste.net.routing.SyncV4PasteReceiveOutcome
import com.destroyedteam.nemessixpaste.syncv4.crypto.SyncV4CryptoGateway
import com.destroyedteam.nemessixpaste.syncv4.dedup.DedupDecision
import com.destroyedteam.nemessixpaste.syncv4.dedup.SyncEventDedupGate
import com.destroyedteam.nemessixpaste.syncv4.discovery.GossipEndpointProvider
import com.destroyedteam.nemessixpaste.syncv4.group.SyncGroupService
import com.destroyedteam.nemessixpaste.syncv4.l1.L1HttpCryptoHelper
import com.destroyedteam.nemessixpaste.syncv4.l1.L1SessionEntry
import com.destroyedteam.nemessixpaste.syncv4.l1.L1SessionLookup
import com.destroyedteam.nemessixpaste.syncv4.l1.L1SessionRegistry
import com.destroyedteam.nemessixpaste.syncv4.l1.V4PasteAckResponse
import com.destroyedteam.nemessixpaste.syncv4.model.SyncEventEnvelope
import com.destroyedteam.nemessixpaste.syncv4.routing.ActivePeerChannel
import com.destroyedteam.nemessixpaste.syncv4.routing.LocalRouteTier
import com.destroyedteam.nemessixpaste.syncv4.routing.PeerChannelArbiterService
import com.destroyedteam.nemessixpaste.syncv4.routing.PeerChannelState
import com.destroyedteam.nemessixpaste.utils.DateUtils
import com.destroyedteam.nemessixpaste.utils.getCodecsUtils
import io.github.oshai.kotlinlogging.KotlinLogging
import io.ktor.client.*
import io.ktor.client.plugins.websocket.*
import io.ktor.server.plugins.*
import io.ktor.server.routing.*
import io.ktor.server.websocket.*
import io.ktor.util.collections.ConcurrentMap
import io.ktor.websocket.*
import kotlinx.atomicfu.atomic
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import kotlin.time.Duration.Companion.milliseconds

private val logger = KotlinLogging.logger("WsV4Routing")

object WsV4FrameType {
    // In-band Noise_XX handshake tags (pre-L1)
    const val HANDSHAKE_MSG1: Byte = 0x01
    const val HANDSHAKE_MSG2: Byte = 0x02
    const val HANDSHAKE_MSG3: Byte = 0x03

    // Post-handshake mandatory L1 AEAD encrypted frame types
    const val ROSTER_DIGEST: Byte = 0x10
    const val ROSTER_EVENTS: Byte = 0x11
    const val ENDPOINT_ANNOUNCE: Byte = 0x12
    const val CHANNEL_PROMOTE: Byte = 0x13
    const val CHANNEL_PROMOTE_ACK: Byte = 0x14
    const val PASTE_ENVELOPE: Byte = 0x20
    const val PASTE_ACK: Byte = 0x21
    const val PASTE_CATCHUP_REQ: Byte = 0x22
    const val PASTE_CATCHUP_RESP: Byte = 0x23
    const val FILE_CHUNK_REQ: Byte = 0x24
    const val FILE_CHUNK_RESP: Byte = 0x25
    const val ICON_REQ: Byte = 0x26
    const val ICON_RESP: Byte = 0x27
    const val PING: Byte = 0x30
    const val PONG: Byte = 0x31
    const val ERROR: Byte = 0x7F
}

@Serializable
data class WsV4RosterDigestPayload(
    val groupId: String,
    val activeKeyEpoch: Long,
    val headHashes: List<String>,
)

@Serializable
data class WsV4RosterEventsPayload(
    val groupId: String,
    val eventsJson: List<String>,
    val loserProofsByHash: Map<String, List<String>> = emptyMap(),
)

@Serializable
data class WsV4EndpointAnnouncePayload(
    val deviceId: String,
    val endpoints: List<String>,
)

@Serializable
data class WsV4ChannelPromotePayload(
    val newGen: Long,
    val oldGen: Long,
    val endpoint: String,
    val rttMs: Double? = null,
)

@Serializable
data class WsV4ChannelPromoteAckPayload(
    val accepted: Boolean,
    val httpStatus: Int,
    val newGen: Long,
    val errorCode: String? = null,
)

@Serializable
data class WsV4ErrorPayload(
    val httpStatus: Int,
    val errorCode: String,
    val message: String,
)

@Serializable
data class WsV4OriginWatermarkEntry(
    val originDeviceId: String,
    val highSeq: Long,
    val seenBitmapB64: String,
)

@Serializable
data class WsV4PasteCatchupReqPayload(
    val groupId: String,
    val watermarks: List<WsV4OriginWatermarkEntry> = emptyList(),
    val maxEvents: Int = 50,
)

@Serializable
data class WsV4PasteCatchupRespPayload(
    val groupId: String,
    val envelope: SyncEventEnvelope,
    val hasMore: Boolean = false,
)

data class WsV4CatchupPage(
    val envelopes: List<SyncEventEnvelope>,
    val hasMore: Boolean = false,
)

@Serializable
data class WsV4FileChunkReqPayload(
    val requestId: String,
    val chunkIndex: Int,
    val pullRequestJson: String,
)

@Serializable
data class WsV4IconReqPayload(
    val requestId: String,
    val source: String,
    val originDeviceId: String? = null,
)

const val WS_V4_BINARY_SLICE_BYTES: Int = 512 * 1024

private const val WS_V4_PULL_STATUS_OK_MORE: Byte = 0
private const val WS_V4_PULL_STATUS_OK_FINAL: Byte = 1
private const val WS_V4_PULL_STATUS_NOT_FOUND: Byte = 2
private const val WS_V4_PULL_STATUS_ERROR: Byte = 3
private const val MAX_WS_V4_PULL_REQ_ID_BYTES: Int = 512

typealias LiveWsV4Connection = WsV4ActiveConnections.LiveWsV4Connection

/**
 * Thread-safe and KMP-compatible correlator for sliced binary `FILE_CHUNK_RESP` and `ICON_RESP`
 * frames over `/ws/sync/v4`.
 */
class WsV4PendingPullRequests {
    private data class PendingEntry(
        val requestId: String,
        val peerDeviceId: String,
        val connectionId: String = "",
        val maxBytes: Int,
        val deferred: CompletableDeferred<ByteArray?>,
        val slices: List<ByteArray> = emptyList(),
        val totalBytes: Int = 0,
    )

    private val pending = atomic<Map<String, PendingEntry>>(emptyMap())

    fun register(
        requestId: String,
        peerDeviceId: String,
        connectionId: String = "",
        maxBytes: Int = 2 * 1024 * 1024,
    ): CompletableDeferred<ByteArray?> {
        val deferred = CompletableDeferred<ByteArray?>()
        val entry =
            PendingEntry(
                requestId = requestId,
                peerDeviceId = peerDeviceId,
                connectionId = connectionId,
                maxBytes = maxBytes,
                deferred = deferred,
            )
        var displaced: PendingEntry?
        while (true) {
            val current = pending.value
            displaced = current[requestId]
            if (pending.compareAndSet(current, current + (requestId to entry))) {
                break
            }
        }
        displaced?.deferred?.cancel()
        return deferred
    }

    fun onBinarySlice(rawPayload: ByteArray): Boolean = onBinarySlice(peerDeviceId = null, rawPayload = rawPayload)

    fun onBinarySlice(
        peerDeviceId: String?,
        rawPayload: ByteArray,
    ): Boolean {
        if (rawPayload.size < 5) return false
        val reqIdLen =
            ((rawPayload[0].toInt() and 0xFF) shl 24) or
                ((rawPayload[1].toInt() and 0xFF) shl 16) or
                ((rawPayload[2].toInt() and 0xFF) shl 8) or
                (rawPayload[3].toInt() and 0xFF)
        if (reqIdLen <= 0 ||
            reqIdLen > MAX_WS_V4_PULL_REQ_ID_BYTES ||
            4 + reqIdLen + 1 > rawPayload.size
        ) {
            return false
        }
        val requestId =
            runCatching { rawPayload.decodeToString(startIndex = 4, endIndex = 4 + reqIdLen) }
                .getOrNull() ?: return false
        val status = rawPayload[4 + reqIdLen]
        if (status !in WS_V4_PULL_STATUS_OK_MORE..WS_V4_PULL_STATUS_ERROR) return false
        val sliceOffset = 4 + reqIdLen + 1
        val sliceLen = rawPayload.size - sliceOffset

        when (status) {
            WS_V4_PULL_STATUS_NOT_FOUND -> {
                while (true) {
                    val current = pending.value
                    val entry = current[requestId] ?: return false
                    if (peerDeviceId != null && entry.peerDeviceId != peerDeviceId) return false
                    if (pending.compareAndSet(current, current - requestId)) {
                        entry.deferred.complete(null)
                        return true
                    }
                }
            }

            WS_V4_PULL_STATUS_ERROR -> {
                while (true) {
                    val current = pending.value
                    val entry = current[requestId] ?: return false
                    if (peerDeviceId != null && entry.peerDeviceId != peerDeviceId) return false
                    if (pending.compareAndSet(current, current - requestId)) {
                        entry.deferred.completeExceptionally(
                            IllegalStateException("Remote WS pull error"),
                        )
                        return true
                    }
                }
            }

            WS_V4_PULL_STATUS_OK_MORE,
            WS_V4_PULL_STATUS_OK_FINAL,
            -> {
                val sliceBytes =
                    if (sliceLen == 0) {
                        ByteArray(0)
                    } else {
                        rawPayload.copyOfRange(sliceOffset, rawPayload.size)
                    }
                while (true) {
                    val current = pending.value
                    val entry = current[requestId] ?: return false
                    if (peerDeviceId != null && entry.peerDeviceId != peerDeviceId) return false
                    if (sliceLen > entry.maxBytes - entry.totalBytes) {
                        if (pending.compareAndSet(current, current - requestId)) {
                            entry.deferred.completeExceptionally(
                                IllegalStateException(
                                    "WS pull response exceeded maxBytes (${entry.maxBytes})",
                                ),
                            )
                            return true
                        }
                        continue
                    }
                    val nextTotal = entry.totalBytes + sliceLen
                    if (status == WS_V4_PULL_STATUS_OK_MORE) {
                        val nextSlices =
                            if (sliceBytes.isEmpty()) entry.slices else entry.slices + sliceBytes
                        val updated = entry.copy(slices = nextSlices, totalBytes = nextTotal)
                        if (pending.compareAndSet(current, current + (requestId to updated))) {
                            return true
                        }
                    } else {
                        if (pending.compareAndSet(current, current - requestId)) {
                            val combined = ByteArray(nextTotal)
                            var offset = 0
                            for (part in entry.slices) {
                                part.copyInto(combined, destinationOffset = offset)
                                offset += part.size
                            }
                            if (sliceBytes.isNotEmpty()) {
                                sliceBytes.copyInto(combined, destinationOffset = offset)
                            }
                            entry.deferred.complete(combined)
                            return true
                        }
                    }
                }
            }

            else -> return false
        }
    }

    fun failConnection(
        peerDeviceId: String,
        connectionId: String,
        reason: String,
        includeUnbound: Boolean = false,
    ) {
        if (connectionId.isBlank() && !includeUnbound) return
        var removed: List<PendingEntry>
        while (true) {
            val current = pending.value
            val matches: (PendingEntry) -> Boolean = { entry ->
                entry.peerDeviceId == peerDeviceId &&
                    (
                        (connectionId.isNotBlank() && entry.connectionId == connectionId) ||
                            (includeUnbound && entry.connectionId.isBlank())
                    )
            }
            removed = current.values.filter(matches)
            if (removed.isEmpty()) return
            val remaining = current.filterValues { !matches(it) }
            if (pending.compareAndSet(current, remaining)) {
                break
            }
        }
        val ex = IllegalStateException(reason)
        removed.forEach { it.deferred.completeExceptionally(ex) }
    }

    fun failPeer(
        peerDeviceId: String,
        reason: String,
    ) {
        var removed: List<PendingEntry>
        while (true) {
            val current = pending.value
            removed = current.values.filter { it.peerDeviceId == peerDeviceId }
            if (removed.isEmpty()) return
            val remaining = current.filterValues { it.peerDeviceId != peerDeviceId }
            if (pending.compareAndSet(current, remaining)) {
                break
            }
        }
        val ex = IllegalStateException(reason)
        removed.forEach { it.deferred.completeExceptionally(ex) }
    }

    fun cancel(requestId: String) {
        while (true) {
            val current = pending.value
            val entry = current[requestId] ?: return
            if (pending.compareAndSet(current, current - requestId)) {
                entry.deferred.cancel()
                return
            }
        }
    }
}

suspend fun sendWsV4BinaryPullResponse(
    crypto: SyncV4CryptoGateway,
    sessionRegistry: L1SessionRegistry,
    conn: LiveWsV4Connection,
    sessionHandle: Long,
    frameType: Byte,
    requestId: String,
    data: ByteArray?,
    error: Boolean = false,
): Result<Unit> =
    runCatching {
        val reqIdBytes = requestId.encodeToByteArray()
        when {
            error -> {
                sendEncryptedWsV4Frame(
                    crypto = crypto,
                    sessionRegistry = sessionRegistry,
                    conn = conn,
                    sessionHandle = sessionHandle,
                    frameType = frameType,
                    plaintext = encodeWsV4BinaryPullSlice(reqIdBytes, WS_V4_PULL_STATUS_ERROR),
                ).getOrThrow()
            }
            data == null -> {
                sendEncryptedWsV4Frame(
                    crypto = crypto,
                    sessionRegistry = sessionRegistry,
                    conn = conn,
                    sessionHandle = sessionHandle,
                    frameType = frameType,
                    plaintext = encodeWsV4BinaryPullSlice(reqIdBytes, WS_V4_PULL_STATUS_NOT_FOUND),
                ).getOrThrow()
            }
            data.isEmpty() -> {
                sendEncryptedWsV4Frame(
                    crypto = crypto,
                    sessionRegistry = sessionRegistry,
                    conn = conn,
                    sessionHandle = sessionHandle,
                    frameType = frameType,
                    plaintext = encodeWsV4BinaryPullSlice(reqIdBytes, WS_V4_PULL_STATUS_OK_FINAL),
                ).getOrThrow()
            }
            else -> {
                var offset = 0
                while (offset < data.size) {
                    val end = minOf(offset + WS_V4_BINARY_SLICE_BYTES, data.size)
                    val status =
                        if (end < data.size) {
                            WS_V4_PULL_STATUS_OK_MORE
                        } else {
                            WS_V4_PULL_STATUS_OK_FINAL
                        }
                    sendEncryptedWsV4Frame(
                        crypto = crypto,
                        sessionRegistry = sessionRegistry,
                        conn = conn,
                        sessionHandle = sessionHandle,
                        frameType = frameType,
                        plaintext =
                            encodeWsV4BinaryPullSlice(
                                reqIdBytes = reqIdBytes,
                                status = status,
                                data = data,
                                offset = offset,
                                length = end - offset,
                            ),
                    ).getOrThrow()
                    offset = end
                }
            }
        }
    }

private fun encodeWsV4BinaryPullSlice(
    reqIdBytes: ByteArray,
    status: Byte,
    data: ByteArray = ByteArray(0),
    offset: Int = 0,
    length: Int = data.size,
): ByteArray {
    val reqLen = reqIdBytes.size
    val headerLen = 4 + reqLen + 1
    val out = ByteArray(headerLen + length)
    out[0] = ((reqLen ushr 24) and 0xFF).toByte()
    out[1] = ((reqLen ushr 16) and 0xFF).toByte()
    out[2] = ((reqLen ushr 8) and 0xFF).toByte()
    out[3] = (reqLen and 0xFF).toByte()
    reqIdBytes.copyInto(out, destinationOffset = 4)
    out[4 + reqLen] = status
    if (length > 0) {
        data.copyInto(out, destinationOffset = headerLen, startIndex = offset, endIndex = offset + length)
    }
    return out
}

/**
 * Tracks live `/ws/sync/v4` sessions per `peerDeviceId` so peer revocation or drained-slot
 * teardown immediately closes live WebSocket connections alongside native L1 handles.
 */
class WsV4ActiveConnections {
    private val sessionsByPeer = ConcurrentMap<String, MutableList<LiveWsV4Connection>>()
    private val mutex = Mutex()

    data class LiveWsV4Connection(
        val sessionIdB64: String,
        val peerDeviceId: String,
        val channelGeneration: Long,
        val wsSession: WebSocketSession,
        val sendMutex: Mutex = Mutex(),
    )

    suspend fun register(conn: LiveWsV4Connection) {
        mutex.withLock {
            val list = sessionsByPeer.getOrPut(conn.peerDeviceId) { mutableListOf() }
            list.add(conn)
        }
    }

    suspend fun unregister(conn: LiveWsV4Connection) {
        mutex.withLock {
            val list = sessionsByPeer[conn.peerDeviceId] ?: return@withLock
            list.removeAll { it.sessionIdB64 == conn.sessionIdB64 && it.wsSession === conn.wsSession }
            if (list.isEmpty()) {
                sessionsByPeer.remove(conn.peerDeviceId)
            }
        }
    }

    suspend fun closePeerConnections(
        peerDeviceId: String,
        reason: String = "L1 session closed",
        code: CloseReason.Codes = CloseReason.Codes.NORMAL,
    ) {
        val conns =
            mutex.withLock {
                sessionsByPeer.remove(peerDeviceId)?.toList().orEmpty()
            }
        conns.forEach { conn ->
            runCatching {
                conn.wsSession.close(CloseReason(code, reason))
            }
        }
    }

    suspend fun closePeerConnectionsForRevocation(
        peerDeviceId: String,
        reason: String = "Peer revoked",
    ) {
        closePeerConnections(
            peerDeviceId = peerDeviceId,
            reason = reason,
            code = CloseReason.Codes.VIOLATED_POLICY,
        )
    }

    suspend fun getPrimaryConnection(peerDeviceId: String): LiveWsV4Connection? =
        mutex.withLock {
            sessionsByPeer[peerDeviceId]?.maxByOrNull { it.channelGeneration }
        }

    suspend fun getConnection(
        peerDeviceId: String,
        sessionIdB64: String,
        channelGeneration: Long? = null,
    ): LiveWsV4Connection? =
        mutex.withLock {
            sessionsByPeer[peerDeviceId]
                ?.firstOrNull { conn ->
                    conn.sessionIdB64 == sessionIdB64 &&
                        (channelGeneration == null || conn.channelGeneration == channelGeneration)
                }
        }

    suspend fun closePeerGeneration(
        peerDeviceId: String,
        channelGeneration: Long,
        reason: String = "WS v4 channel drained",
    ) {
        val conns =
            mutex.withLock {
                sessionsByPeer[peerDeviceId]
                    ?.filter { it.channelGeneration == channelGeneration }
                    .orEmpty()
            }
        conns.forEach { conn ->
            runCatching {
                conn.wsSession.close(CloseReason(CloseReason.Codes.NORMAL, reason))
            }
        }
    }

    suspend fun closeAll(reason: String = "WS v4 runtime stopped") {
        val conns =
            mutex.withLock {
                val all = sessionsByPeer.values.flatMap { it.toList() }
                sessionsByPeer.clear()
                all
            }
        conns.forEach { conn ->
            runCatching {
                conn.wsSession.close(CloseReason(CloseReason.Codes.NORMAL, reason))
            }
        }
    }
}

/**
 * Mounts `/ws/sync/v4` on Ktor [Routing] (RFC-004 v2.1 §§2.5.1, 3.2.3, 3.3.2):
 * 1. Performs 3-message `Noise_XX` handshake in-band (`msg1` <- client, `msg2` -> client, `msg3` <- client).
 * 2. Registers resulting `L1Session` in [L1SessionRegistry] so concurrent `/sync/v4/...` HTTP calls reuse it.
 * 3. Immediately triggers `endorseMemberIfNeeded`, encrypted `ROSTER_DIGEST`, and encrypted `ENDPOINT_ANNOUNCE`.
 * 4. Encrypts/decrypts EVERY post-handshake frame with `l1WsSeal` / `l1WsOpen`.
 * 5. Handles `CHANNEL_PROMOTE(newGen, oldGen)` via `PeerChannelArbiterService.acceptOwnerPromotion`,
 *    rejecting stale generations with `409 L1_STALE_CHANNEL_GEN`.
 */
fun Routing.wsV4Routing(
    crypto: SyncV4CryptoGateway,
    syncGroupService: SyncGroupService,
    sessionRegistry: L1SessionRegistry,
    dedupGate: SyncEventDedupGate,
    channelArbiter: PeerChannelArbiterService? = null,
    gossipEndpointProvider: GossipEndpointProvider? = null,
    activeConnections: WsV4ActiveConnections = WsV4ActiveConnections(),
    localEndpointsProvider: suspend () -> List<String> = { emptyList() },
    classifyEndpointTier: suspend (endpoint: String) -> LocalRouteTier = { LocalRouteTier.TIER_1B },
    onReceivePasteEnvelope: suspend (peerDeviceId: String, envelope: SyncEventEnvelope) -> SyncV4PasteReceiveOutcome =
        { _, _ -> SyncV4PasteReceiveOutcome() },
    nowMs: () -> Long = { DateUtils.nowEpochMilliseconds() },
    pendingPullRequests: WsV4PendingPullRequests? = null,
    onBuildCatchupRequest: (suspend () -> WsV4PasteCatchupReqPayload?)? = null,
    onBuildCatchupEnvelopes: (
        suspend (peerDeviceId: String, request: WsV4PasteCatchupReqPayload) -> List<SyncEventEnvelope>
    )? = null,
    onBuildCatchupPage: (
        suspend (peerDeviceId: String, request: WsV4PasteCatchupReqPayload) -> WsV4CatchupPage
    )? = null,
    onEnvelopeAcceptedForRelay: (
        suspend (sourcePeerDeviceId: String, envelope: SyncEventEnvelope) -> Unit
    )? = null,
    onPullFile: (suspend (peerDeviceId: String, requestJson: String, chunkIndex: Int) -> ByteArray?)? = null,
    onPullIcon: (suspend (peerDeviceId: String, source: String, originDeviceId: String?) -> ByteArray?)? = null,
) {
    val json =
        Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }
    val effectiveBuildCatchupPage: (
        suspend (peerDeviceId: String, request: WsV4PasteCatchupReqPayload) -> WsV4CatchupPage
    )? =
        onBuildCatchupPage ?: onBuildCatchupEnvelopes?.let { legacy ->
            { peerId, req -> WsV4CatchupPage(envelopes = legacy(peerId, req), hasMore = false) }
        }

    webSocket("/ws/sync/v4") {
        val channelGen = call.request.queryParameters["channelGeneration"]?.toLongOrNull() ?: 1L
        if (channelGen < 1L) {
            close(CloseReason(CloseReason.Codes.VIOLATED_POLICY, "Invalid channelGeneration"))
            return@webSocket
        }

        // ---------------------------------------------------------------------
        // Step 1: In-band Noise_XX 3-message handshake (msg1 <-, msg2 ->, msg3 <-)
        // ---------------------------------------------------------------------
        val group = syncGroupService.ensureInitialized()
        val identity = syncGroupService.getLocalIdentity()
        val headHashes =
            runCatching { json.decodeFromString<List<String>>(group.headHashesJson) }.getOrDefault(emptyList())

        val msg1Frame =
            withTimeoutOrNull(WS_V4_HANDSHAKE_TIMEOUT_MS.milliseconds) { receiveBinaryPayload(incoming) }
        if (msg1Frame == null || msg1Frame.isEmpty() || msg1Frame[0] != WsV4FrameType.HANDSHAKE_MSG1) {
            close(CloseReason(CloseReason.Codes.VIOLATED_POLICY, "Expected Noise_XX msg1"))
            return@webSocket
        }
        val msg1Bytes = msg1Frame.copyOfRange(1, msg1Frame.size)
        val codecs = getCodecsUtils()

        val step1 =
            crypto.l1ResponderStep1(
                buildJsonObject {
                    put("localSignSecretB64", identity.signSecretKeyB64)
                    put("localKxSecretB64", identity.kxSecretKeyB64)
                    put("groupId", group.groupId)
                    put("channelGeneration", channelGen)
                    put("activeKeyEpoch", group.activeKeyEpoch)
                    put("headHashes", buildJsonArray { headHashes.forEach { add(it) } })
                    put("msg1B64", codecs.base64Encode(msg1Bytes))
                }.toString(),
            )
        if (step1.isFailure) {
            close(CloseReason(CloseReason.Codes.VIOLATED_POLICY, "Noise_XX step 1 failed"))
            return@webSocket
        }
        val responderHandle = step1.getOrThrow()["handle"]!!.jsonPrimitive.long
        val msg2Bytes = codecs.base64Decode(step1.getOrThrow()["msg2B64"]!!.jsonPrimitive.content)
        var handleConsumed = false

        val sessionEntry: L1SessionEntry =
            try {
                send(Frame.Binary(true, byteArrayOf(WsV4FrameType.HANDSHAKE_MSG2) + msg2Bytes))

                val msg3Frame =
                    withTimeoutOrNull(WS_V4_HANDSHAKE_TIMEOUT_MS.milliseconds) { receiveBinaryPayload(incoming) }
                if (msg3Frame == null || msg3Frame.isEmpty() || msg3Frame[0] != WsV4FrameType.HANDSHAKE_MSG3) {
                    close(CloseReason(CloseReason.Codes.VIOLATED_POLICY, "Expected Noise_XX msg3"))
                    return@webSocket
                }
                val msg3Bytes = msg3Frame.copyOfRange(1, msg3Frame.size)
                val activeMembers = syncGroupService.getActiveMembers()
                handleConsumed = true

                val step2 =
                    crypto.l1ResponderStep2(
                        buildJsonObject {
                            put("handle", responderHandle)
                            put("msg3B64", codecs.base64Encode(msg3Bytes))
                            put("peers", L1HttpCryptoHelper.buildPeersJsonArray(activeMembers))
                        }.toString(),
                    )
                if (step2.isFailure) {
                    logger.warn { "WS v4 Noise_XX msg3 rejected: ${step2.exceptionOrNull()?.message}" }
                    close(CloseReason(CloseReason.Codes.VIOLATED_POLICY, "401 L1_IDENTITY_MISMATCH"))
                    return@webSocket
                }

                val data = step2.getOrThrow()
                val now = nowMs()
                L1SessionEntry(
                    handle = data["sessionHandle"]!!.jsonPrimitive.long,
                    sessionIdB64 = data["sessionIdB64"]!!.jsonPrimitive.content,
                    peerDeviceId = data["peerDeviceId"]!!.jsonPrimitive.content,
                    channelGeneration = data["channelGeneration"]!!.jsonPrimitive.long,
                    isInitiator = false,
                    createdAtMs = now,
                    lastUsedAtMs = now,
                    frameCount = 0L,
                    peerActiveKeyEpoch = data["peerActiveKeyEpoch"]!!.jsonPrimitive.long,
                    peerHeadHashes = data["peerHeadHashes"]?.jsonArray?.map { it.jsonPrimitive.content }.orEmpty(),
                    isWebSocketSession = true,
                    httpReusable = true,
                )
            } finally {
                if (!handleConsumed) {
                    crypto.handleClose(responderHandle)
                }
            }

        // Register L1Session in shared registry so concurrent HTTP /sync/v4/* requests reuse it!
        sessionRegistry.register(sessionEntry)
        val liveConn =
            WsV4ActiveConnections.LiveWsV4Connection(
                sessionIdB64 = sessionEntry.sessionIdB64,
                peerDeviceId = sessionEntry.peerDeviceId,
                channelGeneration = sessionEntry.channelGeneration,
                wsSession = this,
            )
        activeConnections.register(liveConn)

        val remoteIp = runCatching { call.request.origin.remoteAddress }.getOrDefault("unknown")
        logger.info {
            "WS v4 Noise_XX connected: peer=${sessionEntry.peerDeviceId} " +
                "gen=${sessionEntry.channelGeneration} ip=$remoteIp"
        }

        val sessionWorkJob = SupervisorJob(currentCoroutineContext()[Job])
        val sessionWorkScope = CoroutineScope(currentCoroutineContext() + sessionWorkJob)
        val sessionWorkSemaphore = Semaphore(WS_V4_MAX_CONCURRENT_ASYNC_TASKS)

        fun launchSessionTask(
            name: String,
            block: suspend () -> Unit,
        ) {
            sessionWorkScope.launch {
                sessionWorkSemaphore.withPermit {
                    try {
                        block()
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (err: Throwable) {
                        logger.warn(err) {
                            "WS v4 async task '$name' failed for ${sessionEntry.peerDeviceId}"
                        }
                    }
                }
            }
        }

        try {
            // Post-handshake immediate actions: endorseMemberIfNeeded + ROSTER_DIGEST + ENDPOINT_ANNOUNCE
            runCatching { syncGroupService.endorseMemberIfNeeded(sessionEntry.peerDeviceId) }
                .onFailure { logger.debug(it) { "endorseMemberIfNeeded skipped for ${sessionEntry.peerDeviceId}" } }

            val currentGroup = syncGroupService.getActiveGroup()
            val currentHeads =
                runCatching { json.decodeFromString<List<String>>(currentGroup.headHashesJson) }
                    .getOrDefault(emptyList())
            sendEncryptedWsV4Frame(
                crypto = crypto,
                sessionRegistry = sessionRegistry,
                conn = liveConn,
                sessionHandle = sessionEntry.handle,
                frameType = WsV4FrameType.ROSTER_DIGEST,
                plaintext =
                    json
                        .encodeToString(
                            WsV4RosterDigestPayload(
                                groupId = currentGroup.groupId,
                                activeKeyEpoch = currentGroup.activeKeyEpoch,
                                headHashes = currentHeads,
                            ),
                        ).encodeToByteArray(),
            )
            if (sessionEntry.peerHeadHashes.distinct().sorted() != currentHeads.distinct().sorted()) {
                val allEvents = syncGroupService.getAllRosterEventsJson()
                sendEncryptedWsV4Frame(
                    crypto = crypto,
                    sessionRegistry = sessionRegistry,
                    conn = liveConn,
                    sessionHandle = sessionEntry.handle,
                    frameType = WsV4FrameType.ROSTER_EVENTS,
                    plaintext =
                        json
                            .encodeToString(
                                WsV4RosterEventsPayload(
                                    groupId = currentGroup.groupId,
                                    eventsJson = allEvents,
                                ),
                            ).encodeToByteArray(),
                )
            }
            val localEps = runCatching { localEndpointsProvider() }.getOrDefault(emptyList())
            sendEncryptedWsV4Frame(
                crypto = crypto,
                sessionRegistry = sessionRegistry,
                conn = liveConn,
                sessionHandle = sessionEntry.handle,
                frameType = WsV4FrameType.ENDPOINT_ANNOUNCE,
                plaintext =
                    json
                        .encodeToString(
                            WsV4EndpointAnnouncePayload(
                                deviceId = identity.deviceId,
                                endpoints = localEps,
                            ),
                        ).encodeToByteArray(),
            )
            val knownOtherEndpoints =
                collectKnownActivePeerEndpoints(
                    activeMembers = syncGroupService.getActiveMembers(),
                    localDeviceId = identity.deviceId,
                    excludePeerId = sessionEntry.peerDeviceId,
                    gossipEndpointProvider = gossipEndpointProvider,
                    channelArbiter = channelArbiter,
                )
            knownOtherEndpoints.forEach { (otherDeviceId, otherEndpoints) ->
                sendEncryptedWsV4Frame(
                    crypto = crypto,
                    sessionRegistry = sessionRegistry,
                    conn = liveConn,
                    sessionHandle = sessionEntry.handle,
                    frameType = WsV4FrameType.ENDPOINT_ANNOUNCE,
                    plaintext =
                        json
                            .encodeToString(
                                WsV4EndpointAnnouncePayload(
                                    deviceId = otherDeviceId,
                                    endpoints = otherEndpoints,
                                ),
                            ).encodeToByteArray(),
                )
            }
            if (onBuildCatchupRequest != null) {
                val catchupReq =
                    runCatching { onBuildCatchupRequest() }
                        .onFailure { err -> if (err is CancellationException) throw err }
                        .getOrNull()
                if (catchupReq != null) {
                    sendEncryptedWsV4Frame(
                        crypto = crypto,
                        sessionRegistry = sessionRegistry,
                        conn = liveConn,
                        sessionHandle = sessionEntry.handle,
                        frameType = WsV4FrameType.PASTE_CATCHUP_REQ,
                        plaintext = json.encodeToString(catchupReq).encodeToByteArray(),
                    )
                }
            }

            // -----------------------------------------------------------------
            // Step 2: Encrypted L1 WebSocket frame loop
            // -----------------------------------------------------------------
            var catchupPagesReceived = 0
            while (true) {
                val rawFrame =
                    try {
                        receiveBinaryPayload(incoming) ?: break
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (e: Exception) {
                        logger.debug(e) { "WS v4 stream closed for ${sessionEntry.peerDeviceId}" }
                        break
                    }

                val activeLookup = sessionRegistry.lookupForRequest(sessionEntry.sessionIdB64)
                if (activeLookup !is L1SessionLookup.Active) {
                    close(CloseReason(CloseReason.Codes.VIOLATED_POLICY, "401 L1_REKEY_REQUIRED"))
                    break
                }

                // Verify peer wasn't revoked mid-session
                val peerMember =
                    syncGroupService
                        .getActiveMembers()
                        .firstOrNull {
                            it.deviceId == sessionEntry.peerDeviceId && it.state == GroupMemberRecord.STATE_ACTIVE
                        }
                if (peerMember == null) {
                    sessionRegistry.evictPeer(sessionEntry.peerDeviceId)
                    close(CloseReason(CloseReason.Codes.VIOLATED_POLICY, "Peer revoked"))
                    break
                }

                val parsed = parseEncryptedWsV4WireFrame(rawFrame)
                if (parsed == null) {
                    close(CloseReason(CloseReason.Codes.VIOLATED_POLICY, "Malformed encrypted WS v4 frame"))
                    break
                }

                val opened =
                    crypto.l1WsOpen(
                        buildJsonObject {
                            put("sessionHandle", activeLookup.entry.handle)
                            put("frameType", parsed.frameType.toInt() and 0xFF)
                            put("frameSeq", parsed.frameSeq)
                            put("ciphertextB64", codecs.base64Encode(parsed.ciphertext))
                        }.toString(),
                    )
                if (opened.isFailure) {
                    logger.warn {
                        "WS v4 AEAD open failed from ${sessionEntry.peerDeviceId}: ${opened.exceptionOrNull()?.message}"
                    }
                    close(CloseReason(CloseReason.Codes.VIOLATED_POLICY, "L1 WS AEAD authentication failed"))
                    break
                }
                sessionRegistry.recordFrameUse(sessionEntry.sessionIdB64)
                val plaintext = codecs.base64Decode(opened.getOrThrow()["plaintextB64"]!!.jsonPrimitive.content)

                when (parsed.frameType) {
                    WsV4FrameType.ROSTER_DIGEST -> {
                        val digest =
                            runCatching {
                                json.decodeFromString<WsV4RosterDigestPayload>(plaintext.decodeToString())
                            }.getOrNull()
                        if (digest != null) {
                            val localG = syncGroupService.getActiveGroup()
                            val localH =
                                runCatching { json.decodeFromString<List<String>>(localG.headHashesJson) }
                                    .getOrDefault(emptyList())
                            if (digest.groupId == localG.groupId &&
                                digest.headHashes.distinct().sorted() != localH.distinct().sorted()
                            ) {
                                sendEncryptedWsV4Frame(
                                    crypto = crypto,
                                    sessionRegistry = sessionRegistry,
                                    conn = liveConn,
                                    sessionHandle = activeLookup.entry.handle,
                                    frameType = WsV4FrameType.ROSTER_EVENTS,
                                    plaintext =
                                        json
                                            .encodeToString(
                                                WsV4RosterEventsPayload(
                                                    groupId = localG.groupId,
                                                    eventsJson = syncGroupService.getAllRosterEventsJson(),
                                                ),
                                            ).encodeToByteArray(),
                                )
                            }
                        }
                    }

                    WsV4FrameType.ROSTER_EVENTS -> {
                        val payload =
                            runCatching {
                                json.decodeFromString<WsV4RosterEventsPayload>(plaintext.decodeToString())
                            }.getOrNull()
                        if (payload != null) {
                            syncGroupService
                                .ingestRemoteRosterEvents(payload.eventsJson, payload.loserProofsByHash)
                                .onFailure { err ->
                                    logger.warn(err) {
                                        "WS v4 roster ingest rejected from ${sessionEntry.peerDeviceId}"
                                    }
                                }
                        }
                    }

                    WsV4FrameType.ENDPOINT_ANNOUNCE -> {
                        val payload =
                            runCatching {
                                json.decodeFromString<WsV4EndpointAnnouncePayload>(plaintext.decodeToString())
                            }.getOrNull()
                        if (payload != null && payload.deviceId != identity.deviceId) {
                            val allowed =
                                payload.deviceId == sessionEntry.peerDeviceId ||
                                    syncGroupService.getActiveMembers().any { it.deviceId == payload.deviceId }
                            if (allowed) {
                                gossipEndpointProvider?.recordAnnouncedEndpoints(payload.deviceId, payload.endpoints)
                            }
                        }
                    }

                    WsV4FrameType.CHANNEL_PROMOTE -> {
                        val payload =
                            runCatching {
                                json.decodeFromString<WsV4ChannelPromotePayload>(plaintext.decodeToString())
                            }.getOrNull()
                        if (payload != null) {
                            val localTier =
                                runCatching { classifyEndpointTier(payload.endpoint) }
                                    .getOrDefault(LocalRouteTier.TIER_1B)
                            val check =
                                channelArbiter?.acceptOwnerPromotion(
                                    peerDeviceId = sessionEntry.peerDeviceId,
                                    endpoint = payload.endpoint,
                                    localTier = localTier,
                                    newGen = payload.newGen,
                                    rttMs = payload.rttMs,
                                )
                            val accepted = check?.accepted ?: true
                            val status = check?.httpStatus ?: 200
                            val errorCode = check?.errorCode
                            if (accepted) {
                                syncGroupService.updateActiveChannel(
                                    ActivePeerChannel(
                                        deviceId = sessionEntry.peerDeviceId,
                                        state =
                                            when (localTier) {
                                                LocalRouteTier.TIER_1A,
                                                LocalRouteTier.TIER_1B,
                                                -> PeerChannelState.ACTIVE_T1
                                                LocalRouteTier.TIER_2 -> PeerChannelState.ACTIVE_T2
                                                LocalRouteTier.TIER_3 -> PeerChannelState.ACTIVE_T3
                                                LocalRouteTier.EXCLUDED -> PeerChannelState.DISCONNECTED
                                            },
                                        tier = localTier,
                                        endpoint = payload.endpoint,
                                        rttMs = payload.rttMs,
                                        channelGeneration = payload.newGen,
                                        promotedAtMs = nowMs(),
                                    ),
                                )
                            }
                            sendEncryptedWsV4Frame(
                                crypto = crypto,
                                sessionRegistry = sessionRegistry,
                                conn = liveConn,
                                sessionHandle = activeLookup.entry.handle,
                                frameType = WsV4FrameType.CHANNEL_PROMOTE_ACK,
                                plaintext =
                                    json
                                        .encodeToString(
                                            WsV4ChannelPromoteAckPayload(
                                                accepted = accepted,
                                                httpStatus = status,
                                                newGen = payload.newGen,
                                                errorCode = errorCode,
                                            ),
                                        ).encodeToByteArray(),
                            )
                        }
                    }

                    WsV4FrameType.PASTE_ENVELOPE -> {
                        val genCheck =
                            channelArbiter?.validateIncomingGeneration(
                                peerDeviceId = sessionEntry.peerDeviceId,
                                incomingGen = sessionEntry.channelGeneration,
                                isNewPush = true,
                            )
                        if (genCheck != null && !genCheck.accepted) {
                            sendEncryptedWsV4Frame(
                                crypto = crypto,
                                sessionRegistry = sessionRegistry,
                                conn = liveConn,
                                sessionHandle = activeLookup.entry.handle,
                                frameType = WsV4FrameType.ERROR,
                                plaintext =
                                    json
                                        .encodeToString(
                                            WsV4ErrorPayload(
                                                httpStatus = genCheck.httpStatus,
                                                errorCode =
                                                    genCheck.errorCode
                                                        ?: PeerChannelArbiterService.STALE_CHANNEL_GEN_CODE,
                                                message =
                                                    "Stale WS channelGeneration=${sessionEntry.channelGeneration}",
                                            ),
                                        ).encodeToByteArray(),
                            )
                            continue
                        }

                        val envelope =
                            runCatching { json.decodeFromString<SyncEventEnvelope>(plaintext.decodeToString()) }
                                .getOrNull()
                        if (envelope != null) {
                            val ack =
                                processIncomingWsV4PasteEnvelope(
                                    crypto = crypto,
                                    syncGroupService = syncGroupService,
                                    dedupGate = dedupGate,
                                    peerDeviceId = sessionEntry.peerDeviceId,
                                    allowReceive = peerMember.allowReceive,
                                    envelope = envelope,
                                    onReceivePasteEnvelope = onReceivePasteEnvelope,
                                    onEnvelopeAcceptedForRelay = onEnvelopeAcceptedForRelay,
                                    asyncRelayDispatcher = { relayBlock ->
                                        launchSessionTask("relay") { relayBlock() }
                                    },
                                )
                            if (ack != null) {
                                sendEncryptedWsV4Frame(
                                    crypto = crypto,
                                    sessionRegistry = sessionRegistry,
                                    conn = liveConn,
                                    sessionHandle = activeLookup.entry.handle,
                                    frameType = WsV4FrameType.PASTE_ACK,
                                    plaintext = json.encodeToString(ack).encodeToByteArray(),
                                )
                            }
                        }
                    }

                    WsV4FrameType.PASTE_CATCHUP_REQ -> {
                        val reqHandle = activeLookup.entry.handle
                        val allowSend = peerMember.allowSend
                        launchSessionTask("catchup-req") {
                            handleWsV4PasteCatchupReq(
                                crypto = crypto,
                                syncGroupService = syncGroupService,
                                sessionRegistry = sessionRegistry,
                                conn = liveConn,
                                sessionHandle = reqHandle,
                                peerDeviceId = sessionEntry.peerDeviceId,
                                allowSend = allowSend,
                                plaintext = plaintext,
                                json = json,
                                onBuildCatchupPage = effectiveBuildCatchupPage,
                            )
                        }
                    }

                    WsV4FrameType.PASTE_CATCHUP_RESP -> {
                        val resp =
                            runCatching {
                                json.decodeFromString<WsV4PasteCatchupRespPayload>(plaintext.decodeToString())
                            }.getOrNull()
                        if (resp != null && resp.groupId == syncGroupService.getActiveGroup().groupId) {
                            val ack =
                                processIncomingWsV4PasteEnvelope(
                                    crypto = crypto,
                                    syncGroupService = syncGroupService,
                                    dedupGate = dedupGate,
                                    peerDeviceId = sessionEntry.peerDeviceId,
                                    allowReceive = peerMember.allowReceive,
                                    envelope = resp.envelope,
                                    onReceivePasteEnvelope = onReceivePasteEnvelope,
                                    onEnvelopeAcceptedForRelay = onEnvelopeAcceptedForRelay,
                                    asyncRelayDispatcher = { relayBlock ->
                                        launchSessionTask("relay") { relayBlock() }
                                    },
                                )
                            val acceptedOrDup = ack?.status == "ACCEPTED" || ack?.status == "DUPLICATE_ACK"
                            if (peerMember.allowReceive &&
                                acceptedOrDup &&
                                resp.hasMore &&
                                catchupPagesReceived < MAX_CATCHUP_PAGES &&
                                onBuildCatchupRequest != null
                            ) {
                                catchupPagesReceived += 1
                                val nextReq =
                                    runCatching { onBuildCatchupRequest() }
                                        .onFailure { err -> if (err is CancellationException) throw err }
                                        .getOrNull()
                                if (nextReq != null) {
                                    sendEncryptedWsV4Frame(
                                        crypto = crypto,
                                        sessionRegistry = sessionRegistry,
                                        conn = liveConn,
                                        sessionHandle = activeLookup.entry.handle,
                                        frameType = WsV4FrameType.PASTE_CATCHUP_REQ,
                                        plaintext = json.encodeToString(nextReq).encodeToByteArray(),
                                    )
                                }
                            }
                        }
                    }

                    WsV4FrameType.FILE_CHUNK_REQ -> {
                        val reqHandle = activeLookup.entry.handle
                        launchSessionTask("file-chunk-req") {
                            handleWsV4FileChunkReq(
                                crypto = crypto,
                                syncGroupService = syncGroupService,
                                sessionRegistry = sessionRegistry,
                                conn = liveConn,
                                sessionHandle = reqHandle,
                                peerDeviceId = sessionEntry.peerDeviceId,
                                plaintext = plaintext,
                                json = json,
                                onPullFile = onPullFile,
                            )
                        }
                    }

                    WsV4FrameType.ICON_REQ -> {
                        val reqHandle = activeLookup.entry.handle
                        launchSessionTask("icon-req") {
                            handleWsV4IconReq(
                                crypto = crypto,
                                syncGroupService = syncGroupService,
                                sessionRegistry = sessionRegistry,
                                conn = liveConn,
                                sessionHandle = reqHandle,
                                peerDeviceId = sessionEntry.peerDeviceId,
                                plaintext = plaintext,
                                json = json,
                                onPullIcon = onPullIcon,
                            )
                        }
                    }

                    WsV4FrameType.FILE_CHUNK_RESP,
                    WsV4FrameType.ICON_RESP,
                    -> {
                        pendingPullRequests?.onBinarySlice(sessionEntry.peerDeviceId, plaintext)
                    }

                    WsV4FrameType.PING -> {
                        sendEncryptedWsV4Frame(
                            crypto = crypto,
                            sessionRegistry = sessionRegistry,
                            conn = liveConn,
                            sessionHandle = activeLookup.entry.handle,
                            frameType = WsV4FrameType.PONG,
                            plaintext = plaintext,
                        )
                    }

                    WsV4FrameType.PASTE_ACK,
                    WsV4FrameType.PONG,
                    WsV4FrameType.CHANNEL_PROMOTE_ACK,
                    -> {
                        logger.debug {
                            "Received WS v4 ack/pong frameType=${parsed.frameType} from ${sessionEntry.peerDeviceId}"
                        }
                    }

                    else -> {
                        logger.debug {
                            "Ignoring unknown WS v4 frameType=${parsed.frameType} from ${sessionEntry.peerDeviceId}"
                        }
                    }
                }
            }
        } finally {
            withContext(NonCancellable) {
                withTimeoutOrNull(WS_V4_SHUTDOWN_JOIN_TIMEOUT_MS.milliseconds) {
                    sessionWorkJob.cancelAndJoin()
                } ?: sessionWorkJob.cancel()
                activeConnections.unregister(liveConn)
                sessionRegistry.removeSession(sessionEntry.sessionIdB64)
                if (activeConnections.getPrimaryConnection(sessionEntry.peerDeviceId) == null) {
                    pendingPullRequests?.failPeer(sessionEntry.peerDeviceId, "WS connection closed")
                } else {
                    pendingPullRequests?.failConnection(
                        peerDeviceId = sessionEntry.peerDeviceId,
                        connectionId = sessionEntry.sessionIdB64,
                        reason = "WS connection closed",
                    )
                }
                logger.info {
                    "WS v4 disconnected: peer=${sessionEntry.peerDeviceId} gen=${sessionEntry.channelGeneration}"
                }
            }
        }
    }
}

/**
 * Initiator-side `/ws/sync/v4` connector performing the in-band `Noise_XX` handshake,
 * registering the `L1Session` in [L1SessionRegistry], and providing encrypted frame helpers.
 */
class WsV4ClientConnector(
    private val crypto: SyncV4CryptoGateway,
    private val syncGroupService: SyncGroupService,
    private val sessionRegistry: L1SessionRegistry,
    private val httpClient: HttpClient,
    private val nowMs: () -> Long = { DateUtils.nowEpochMilliseconds() },
    private val activeConnections: WsV4ActiveConnections? = null,
) {
    private val codecs = getCodecsUtils()
    private val json =
        Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

    suspend fun connectAndRun(
        host: String,
        port: Int,
        channelGeneration: Long = 1L,
        onConnected: suspend (session: L1SessionEntry, wsSession: DefaultClientWebSocketSession) -> Unit,
    ): Result<L1SessionEntry> =
        connectAndRunInternal(
            host = host,
            port = port,
            channelGeneration = channelGeneration,
            registry = activeConnections,
        ) { entry, wsSession, _ ->
            onConnected(entry, wsSession)
        }

    /**
     * Establishes and owns a complete client-side WS v4 session. Unlike the legacy
     * [connectAndRun] callback, this method does not return until the encrypted socket closes.
     */
    suspend fun runManagedSession(
        endpoint: String,
        channelGeneration: Long,
        activeConnections: WsV4ActiveConnections,
        dedupGate: SyncEventDedupGate,
        channelArbiter: PeerChannelArbiterService?,
        gossipEndpointProvider: GossipEndpointProvider?,
        localEndpointsProvider: suspend () -> List<String>,
        onReceivePasteEnvelope: suspend (String, SyncEventEnvelope) -> SyncV4PasteReceiveOutcome,
        onPeerEndpointsDiscovered: suspend (String, List<String>) -> Unit = { _, _ -> },
        onHandshakeComplete: suspend (L1SessionEntry) -> Unit = {},
        pendingPullRequests: WsV4PendingPullRequests? = null,
        onBuildCatchupRequest: (suspend () -> WsV4PasteCatchupReqPayload?)? = null,
        onBuildCatchupEnvelopes: (
            suspend (peerDeviceId: String, request: WsV4PasteCatchupReqPayload) -> List<SyncEventEnvelope>
        )? = null,
        onBuildCatchupPage: (
            suspend (peerDeviceId: String, request: WsV4PasteCatchupReqPayload) -> WsV4CatchupPage
        )? = null,
        onEnvelopeAcceptedForRelay: (
            suspend (sourcePeerDeviceId: String, envelope: SyncEventEnvelope) -> Unit
        )? = null,
        onPullFile: (suspend (peerDeviceId: String, requestJson: String, chunkIndex: Int) -> ByteArray?)? = null,
        onPullIcon: (suspend (peerDeviceId: String, source: String, originDeviceId: String?) -> ByteArray?)? = null,
    ): Result<Unit> {
        val target =
            parseWsV4Endpoint(endpoint)
                ?: return Result.failure(IllegalArgumentException("Invalid WS v4 endpoint: $endpoint"))
        val effectiveBuildCatchupPage: (
            suspend (peerDeviceId: String, request: WsV4PasteCatchupReqPayload) -> WsV4CatchupPage
        )? =
            onBuildCatchupPage ?: onBuildCatchupEnvelopes?.let { legacy ->
                { peerId, req -> WsV4CatchupPage(envelopes = legacy(peerId, req), hasMore = false) }
            }
        return connectAndRunInternal(
            host = target.host,
            port = target.port,
            channelGeneration = channelGeneration,
            registry = activeConnections,
            deferHttpReuseUntilFirstFrame = true,
        ) { entry, wsSession, conn ->
            val sessionWorkJob = SupervisorJob(currentCoroutineContext()[Job])
            val sessionWorkScope = CoroutineScope(currentCoroutineContext() + sessionWorkJob)
            val sessionWorkSemaphore = Semaphore(WS_V4_MAX_CONCURRENT_ASYNC_TASKS)

            fun launchSessionTask(
                name: String,
                block: suspend () -> Unit,
            ) {
                sessionWorkScope.launch {
                    sessionWorkSemaphore.withPermit {
                        try {
                            block()
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (err: Throwable) {
                            logger.warn(err) {
                                "WS v4 async task '$name' failed for ${entry.peerDeviceId}"
                            }
                        }
                    }
                }
            }

            try {
                onHandshakeComplete(entry)
                runCatching { syncGroupService.endorseMemberIfNeeded(entry.peerDeviceId) }
                val group = syncGroupService.getActiveGroup()
                val localIdentity = syncGroupService.getLocalIdentity()
                val localHeads = decodeHeadHashes(group.headHashesJson)
                sendEncryptedWsV4Frame(
                    crypto = crypto,
                    sessionRegistry = sessionRegistry,
                    conn = conn,
                    sessionHandle = entry.handle,
                    frameType = WsV4FrameType.ROSTER_DIGEST,
                    plaintext =
                        json
                            .encodeToString(
                                WsV4RosterDigestPayload(group.groupId, group.activeKeyEpoch, localHeads),
                            ).encodeToByteArray(),
                ).getOrThrow()
                if (entry.peerHeadHashes.distinct().sorted() != localHeads.distinct().sorted()) {
                    sendRosterEvents(conn, entry.handle, group.groupId)
                }
                sendEncryptedWsV4Frame(
                    crypto = crypto,
                    sessionRegistry = sessionRegistry,
                    conn = conn,
                    sessionHandle = entry.handle,
                    frameType = WsV4FrameType.ENDPOINT_ANNOUNCE,
                    plaintext =
                        json
                            .encodeToString(
                                WsV4EndpointAnnouncePayload(localIdentity.deviceId, localEndpointsProvider()),
                            ).encodeToByteArray(),
                ).getOrThrow()
                val knownOtherEndpoints =
                    collectKnownActivePeerEndpoints(
                        activeMembers = syncGroupService.getActiveMembers(),
                        localDeviceId = localIdentity.deviceId,
                        excludePeerId = entry.peerDeviceId,
                        gossipEndpointProvider = gossipEndpointProvider,
                        channelArbiter = channelArbiter,
                    )
                knownOtherEndpoints.forEach { (otherDeviceId, otherEndpoints) ->
                    sendEncryptedWsV4Frame(
                        crypto = crypto,
                        sessionRegistry = sessionRegistry,
                        conn = conn,
                        sessionHandle = entry.handle,
                        frameType = WsV4FrameType.ENDPOINT_ANNOUNCE,
                        plaintext =
                            json
                                .encodeToString(
                                    WsV4EndpointAnnouncePayload(otherDeviceId, otherEndpoints),
                                ).encodeToByteArray(),
                    ).getOrThrow()
                }
                if (onBuildCatchupRequest != null) {
                    val catchupReq =
                        runCatching { onBuildCatchupRequest() }
                            .onFailure { err -> if (err is CancellationException) throw err }
                            .getOrNull()
                    if (catchupReq != null) {
                        sendEncryptedWsV4Frame(
                            crypto = crypto,
                            sessionRegistry = sessionRegistry,
                            conn = conn,
                            sessionHandle = entry.handle,
                            frameType = WsV4FrameType.PASTE_CATCHUP_REQ,
                            plaintext = json.encodeToString(catchupReq).encodeToByteArray(),
                        ).getOrThrow()
                    }
                }

                var serverConfirmedSession = false
                var catchupPagesReceived = 0
                while (true) {
                    val opened =
                        try {
                            receiveEncryptedWsV4Frame(
                                crypto = crypto,
                                sessionHandle = entry.handle,
                                incoming = wsSession.incoming,
                            ) ?: break
                        } catch (ce: CancellationException) {
                            if (!currentCoroutineContext().isActive) throw ce
                            break
                        } catch (error: Throwable) {
                            logger.debug(error) { "Managed WS v4 session closed for ${entry.peerDeviceId}" }
                            break
                        }
                    if (!serverConfirmedSession) {
                        serverConfirmedSession = true
                        sessionRegistry.markHttpReusable(entry.sessionIdB64)
                    }
                    val (frameType, plaintext) = opened
                    val activeLookup = sessionRegistry.lookupForRequest(entry.sessionIdB64)
                    if (activeLookup !is L1SessionLookup.Active) break

                    val peerMember =
                        syncGroupService
                            .getActiveMembers()
                            .firstOrNull {
                                it.deviceId == entry.peerDeviceId &&
                                    it.state == GroupMemberRecord.STATE_ACTIVE
                            }
                    if (peerMember == null) {
                        sessionRegistry.evictPeer(entry.peerDeviceId)
                        runCatching {
                            wsSession.close(CloseReason(CloseReason.Codes.VIOLATED_POLICY, "Peer revoked"))
                        }
                        break
                    }

                    when (frameType) {
                        WsV4FrameType.ROSTER_DIGEST -> {
                            val digest =
                                runCatching {
                                    json.decodeFromString<WsV4RosterDigestPayload>(plaintext.decodeToString())
                                }.getOrNull()
                            val currentGroup = syncGroupService.getActiveGroup()
                            val currentHeads = decodeHeadHashes(currentGroup.headHashesJson)
                            if (digest != null &&
                                digest.groupId == currentGroup.groupId &&
                                digest.headHashes.distinct().sorted() != currentHeads.distinct().sorted()
                            ) {
                                sendRosterEvents(conn, activeLookup.entry.handle, currentGroup.groupId)
                            }
                        }

                        WsV4FrameType.ROSTER_EVENTS -> {
                            runCatching {
                                json.decodeFromString<WsV4RosterEventsPayload>(plaintext.decodeToString())
                            }.getOrNull()?.let { payload ->
                                syncGroupService.ingestRemoteRosterEvents(
                                    payload.eventsJson,
                                    payload.loserProofsByHash,
                                )
                            }
                        }

                        WsV4FrameType.ENDPOINT_ANNOUNCE -> {
                            runCatching {
                                json.decodeFromString<WsV4EndpointAnnouncePayload>(plaintext.decodeToString())
                            }.getOrNull()?.takeIf { it.deviceId != localIdentity.deviceId }?.let { payload ->
                                val allowed =
                                    payload.deviceId == entry.peerDeviceId ||
                                        syncGroupService.getActiveMembers().any { it.deviceId == payload.deviceId }
                                if (allowed) {
                                    gossipEndpointProvider?.recordAnnouncedEndpoints(
                                        payload.deviceId,
                                        payload.endpoints,
                                    )
                                    onPeerEndpointsDiscovered(payload.deviceId, payload.endpoints)
                                }
                            }
                        }

                        WsV4FrameType.CHANNEL_PROMOTE -> {
                            val payload =
                                runCatching {
                                    json.decodeFromString<WsV4ChannelPromotePayload>(plaintext.decodeToString())
                                }.getOrNull()
                            if (payload != null) {
                                val check =
                                    channelArbiter?.acceptOwnerPromotion(
                                        peerDeviceId = entry.peerDeviceId,
                                        endpoint = payload.endpoint,
                                        localTier = LocalRouteTier.TIER_1B,
                                        newGen = payload.newGen,
                                        rttMs = payload.rttMs,
                                    )
                                sendEncryptedWsV4Frame(
                                    crypto = crypto,
                                    sessionRegistry = sessionRegistry,
                                    conn = conn,
                                    sessionHandle = activeLookup.entry.handle,
                                    frameType = WsV4FrameType.CHANNEL_PROMOTE_ACK,
                                    plaintext =
                                        json
                                            .encodeToString(
                                                WsV4ChannelPromoteAckPayload(
                                                    accepted = check?.accepted ?: true,
                                                    httpStatus = check?.httpStatus ?: 200,
                                                    newGen = payload.newGen,
                                                    errorCode = check?.errorCode,
                                                ),
                                            ).encodeToByteArray(),
                                ).getOrThrow()
                            }
                        }

                        WsV4FrameType.PASTE_ENVELOPE -> {
                            val genCheck =
                                channelArbiter?.validateIncomingGeneration(
                                    peerDeviceId = entry.peerDeviceId,
                                    incomingGen = entry.channelGeneration,
                                    isNewPush = true,
                                )
                            if (genCheck != null && !genCheck.accepted) {
                                sendEncryptedWsV4Frame(
                                    crypto = crypto,
                                    sessionRegistry = sessionRegistry,
                                    conn = conn,
                                    sessionHandle = activeLookup.entry.handle,
                                    frameType = WsV4FrameType.ERROR,
                                    plaintext =
                                        json
                                            .encodeToString(
                                                WsV4ErrorPayload(
                                                    httpStatus = genCheck.httpStatus,
                                                    errorCode =
                                                        genCheck.errorCode
                                                            ?: PeerChannelArbiterService.STALE_CHANNEL_GEN_CODE,
                                                    message =
                                                        "Stale WS channelGeneration=${entry.channelGeneration}",
                                                ),
                                            ).encodeToByteArray(),
                                ).getOrThrow()
                                continue
                            }
                            val envelope =
                                runCatching {
                                    json.decodeFromString<SyncEventEnvelope>(plaintext.decodeToString())
                                }.getOrNull() ?: continue
                            val ack =
                                processIncomingWsV4PasteEnvelope(
                                    crypto = crypto,
                                    syncGroupService = syncGroupService,
                                    dedupGate = dedupGate,
                                    peerDeviceId = entry.peerDeviceId,
                                    allowReceive = peerMember.allowReceive,
                                    envelope = envelope,
                                    onReceivePasteEnvelope = onReceivePasteEnvelope,
                                    onEnvelopeAcceptedForRelay = onEnvelopeAcceptedForRelay,
                                    asyncRelayDispatcher = { relayBlock ->
                                        launchSessionTask("relay") { relayBlock() }
                                    },
                                )
                            if (ack != null) {
                                sendEncryptedWsV4Frame(
                                    crypto = crypto,
                                    sessionRegistry = sessionRegistry,
                                    conn = conn,
                                    sessionHandle = activeLookup.entry.handle,
                                    frameType = WsV4FrameType.PASTE_ACK,
                                    plaintext = json.encodeToString(ack).encodeToByteArray(),
                                ).getOrThrow()
                            }
                        }

                        WsV4FrameType.PASTE_CATCHUP_REQ -> {
                            val reqHandle = activeLookup.entry.handle
                            val allowSend = peerMember.allowSend
                            launchSessionTask("catchup-req") {
                                handleWsV4PasteCatchupReq(
                                    crypto = crypto,
                                    syncGroupService = syncGroupService,
                                    sessionRegistry = sessionRegistry,
                                    conn = conn,
                                    sessionHandle = reqHandle,
                                    peerDeviceId = entry.peerDeviceId,
                                    allowSend = allowSend,
                                    plaintext = plaintext,
                                    json = json,
                                    onBuildCatchupPage = effectiveBuildCatchupPage,
                                )
                            }
                        }

                        WsV4FrameType.PASTE_CATCHUP_RESP -> {
                            val resp =
                                runCatching {
                                    json.decodeFromString<WsV4PasteCatchupRespPayload>(plaintext.decodeToString())
                                }.getOrNull()
                            if (resp != null && resp.groupId == syncGroupService.getActiveGroup().groupId) {
                                val ack =
                                    processIncomingWsV4PasteEnvelope(
                                        crypto = crypto,
                                        syncGroupService = syncGroupService,
                                        dedupGate = dedupGate,
                                        peerDeviceId = entry.peerDeviceId,
                                        allowReceive = peerMember.allowReceive,
                                        envelope = resp.envelope,
                                        onReceivePasteEnvelope = onReceivePasteEnvelope,
                                        onEnvelopeAcceptedForRelay = onEnvelopeAcceptedForRelay,
                                        asyncRelayDispatcher = { relayBlock ->
                                            launchSessionTask("relay") { relayBlock() }
                                        },
                                    )
                                val acceptedOrDup = ack?.status == "ACCEPTED" || ack?.status == "DUPLICATE_ACK"
                                if (peerMember.allowReceive &&
                                    acceptedOrDup &&
                                    resp.hasMore &&
                                    catchupPagesReceived < MAX_CATCHUP_PAGES &&
                                    onBuildCatchupRequest != null
                                ) {
                                    catchupPagesReceived += 1
                                    val nextReq =
                                        runCatching { onBuildCatchupRequest() }
                                            .onFailure { err -> if (err is CancellationException) throw err }
                                            .getOrNull()
                                    if (nextReq != null) {
                                        sendEncryptedWsV4Frame(
                                            crypto = crypto,
                                            sessionRegistry = sessionRegistry,
                                            conn = conn,
                                            sessionHandle = activeLookup.entry.handle,
                                            frameType = WsV4FrameType.PASTE_CATCHUP_REQ,
                                            plaintext = json.encodeToString(nextReq).encodeToByteArray(),
                                        )
                                    }
                                }
                            }
                        }

                        WsV4FrameType.FILE_CHUNK_REQ -> {
                            val reqHandle = activeLookup.entry.handle
                            launchSessionTask("file-chunk-req") {
                                handleWsV4FileChunkReq(
                                    crypto = crypto,
                                    syncGroupService = syncGroupService,
                                    sessionRegistry = sessionRegistry,
                                    conn = conn,
                                    sessionHandle = reqHandle,
                                    peerDeviceId = entry.peerDeviceId,
                                    plaintext = plaintext,
                                    json = json,
                                    onPullFile = onPullFile,
                                )
                            }
                        }

                        WsV4FrameType.ICON_REQ -> {
                            val reqHandle = activeLookup.entry.handle
                            launchSessionTask("icon-req") {
                                handleWsV4IconReq(
                                    crypto = crypto,
                                    syncGroupService = syncGroupService,
                                    sessionRegistry = sessionRegistry,
                                    conn = conn,
                                    sessionHandle = reqHandle,
                                    peerDeviceId = entry.peerDeviceId,
                                    plaintext = plaintext,
                                    json = json,
                                    onPullIcon = onPullIcon,
                                )
                            }
                        }

                        WsV4FrameType.FILE_CHUNK_RESP,
                        WsV4FrameType.ICON_RESP,
                        -> {
                            pendingPullRequests?.onBinarySlice(entry.peerDeviceId, plaintext)
                        }

                        WsV4FrameType.PING -> {
                            sendEncryptedWsV4Frame(
                                crypto = crypto,
                                sessionRegistry = sessionRegistry,
                                conn = conn,
                                sessionHandle = activeLookup.entry.handle,
                                frameType = WsV4FrameType.PONG,
                                plaintext = plaintext,
                            ).getOrThrow()
                        }
                    }
                }
            } finally {
                withContext(NonCancellable) {
                    withTimeoutOrNull(WS_V4_SHUTDOWN_JOIN_TIMEOUT_MS.milliseconds) {
                        sessionWorkJob.cancelAndJoin()
                    } ?: sessionWorkJob.cancel()
                    activeConnections.unregister(conn)
                    if (activeConnections.getPrimaryConnection(entry.peerDeviceId) == null) {
                        pendingPullRequests?.failPeer(entry.peerDeviceId, "WS connection closed")
                    } else {
                        pendingPullRequests?.failConnection(
                            peerDeviceId = entry.peerDeviceId,
                            connectionId = entry.sessionIdB64,
                            reason = "WS connection closed",
                        )
                    }
                }
            }
        }.map { Unit }
    }

    suspend fun sendChannelPromote(
        conn: WsV4ActiveConnections.LiveWsV4Connection,
        sessionHandle: Long,
        newGen: Long,
        oldGen: Long,
        endpoint: String = "",
    ): Result<Unit> =
        sendEncryptedWsV4Frame(
            crypto = crypto,
            sessionRegistry = sessionRegistry,
            conn = conn,
            sessionHandle = sessionHandle,
            frameType = WsV4FrameType.CHANNEL_PROMOTE,
            plaintext =
                json
                    .encodeToString(
                        WsV4ChannelPromotePayload(
                            newGen = newGen,
                            oldGen = oldGen,
                            endpoint = endpoint,
                        ),
                    ).encodeToByteArray(),
        ).map { Unit }

    private suspend fun sendRosterEvents(
        conn: WsV4ActiveConnections.LiveWsV4Connection,
        sessionHandle: Long,
        groupId: String,
    ) {
        sendEncryptedWsV4Frame(
            crypto = crypto,
            sessionRegistry = sessionRegistry,
            conn = conn,
            sessionHandle = sessionHandle,
            frameType = WsV4FrameType.ROSTER_EVENTS,
            plaintext =
                json
                    .encodeToString(
                        WsV4RosterEventsPayload(groupId, syncGroupService.getAllRosterEventsJson()),
                    ).encodeToByteArray(),
        ).getOrThrow()
    }

    private suspend fun connectAndRunInternal(
        host: String,
        port: Int,
        channelGeneration: Long,
        registry: WsV4ActiveConnections?,
        deferHttpReuseUntilFirstFrame: Boolean = false,
        onConnected: suspend (
            session: L1SessionEntry,
            wsSession: DefaultClientWebSocketSession,
            conn: WsV4ActiveConnections.LiveWsV4Connection,
        ) -> Unit,
    ): Result<L1SessionEntry> =
        runCatching {
            val group = syncGroupService.ensureInitialized()
            val identity = syncGroupService.getLocalIdentity()
            val activeMembers = syncGroupService.getActiveMembers()
            val headHashes =
                runCatching { json.decodeFromString<List<String>>(group.headHashesJson) }.getOrDefault(emptyList())

            var established: L1SessionEntry? = null
            httpClient.webSocket(host = host, port = port, path = "/ws/sync/v4?channelGeneration=$channelGeneration") {
                val startResp =
                    crypto
                        .l1InitiatorStart(
                            buildJsonObject {
                                put("localSignSecretB64", identity.signSecretKeyB64)
                                put("localKxSecretB64", identity.kxSecretKeyB64)
                                put("groupId", group.groupId)
                                put("channelGeneration", channelGeneration)
                                put("activeKeyEpoch", group.activeKeyEpoch)
                                put("headHashes", buildJsonArray { headHashes.forEach { add(it) } })
                            }.toString(),
                        ).getOrThrow()
                val initHandle = startResp["handle"]!!.jsonPrimitive.long
                val msg1Bytes = codecs.base64Decode(startResp["msg1B64"]!!.jsonPrimitive.content)
                var handleConsumed = false

                val entry =
                    try {
                        send(Frame.Binary(true, byteArrayOf(WsV4FrameType.HANDSHAKE_MSG1) + msg1Bytes))
                        val msg2Frame =
                            withTimeoutOrNull(WS_V4_HANDSHAKE_TIMEOUT_MS.milliseconds) {
                                receiveBinaryPayload(incoming)
                            } ?: error("Timed out waiting for Noise_XX msg2")
                        require(msg2Frame.isNotEmpty() && msg2Frame[0] == WsV4FrameType.HANDSHAKE_MSG2) {
                            "Invalid Noise_XX msg2 frame"
                        }
                        val msg2Bytes = msg2Frame.copyOfRange(1, msg2Frame.size)
                        handleConsumed = true

                        val step2 =
                            crypto
                                .l1InitiatorStep2(
                                    buildJsonObject {
                                        put("handle", initHandle)
                                        put("msg2B64", codecs.base64Encode(msg2Bytes))
                                        put("peers", L1HttpCryptoHelper.buildPeersJsonArray(activeMembers))
                                    }.toString(),
                                ).getOrThrow()
                        val verifiedPeerId = step2["peerDeviceId"]!!.jsonPrimitive.content

                        val msg3Bytes = codecs.base64Decode(step2["msg3B64"]!!.jsonPrimitive.content)
                        send(Frame.Binary(true, byteArrayOf(WsV4FrameType.HANDSHAKE_MSG3) + msg3Bytes))

                        val now = nowMs()
                        L1SessionEntry(
                            handle = step2["sessionHandle"]!!.jsonPrimitive.long,
                            sessionIdB64 = step2["sessionIdB64"]!!.jsonPrimitive.content,
                            peerDeviceId = verifiedPeerId,
                            channelGeneration = step2["channelGeneration"]!!.jsonPrimitive.long,
                            isInitiator = true,
                            createdAtMs = now,
                            lastUsedAtMs = now,
                            frameCount = 0L,
                            peerActiveKeyEpoch = step2["peerActiveKeyEpoch"]!!.jsonPrimitive.long,
                            peerHeadHashes =
                                step2["peerHeadHashes"]?.jsonArray?.map { it.jsonPrimitive.content }.orEmpty(),
                            isWebSocketSession = true,
                            httpReusable = !deferHttpReuseUntilFirstFrame,
                        )
                    } finally {
                        if (!handleConsumed) {
                            crypto.handleClose(initHandle)
                        }
                    }

                sessionRegistry.register(entry)
                val liveConn =
                    WsV4ActiveConnections.LiveWsV4Connection(
                        sessionIdB64 = entry.sessionIdB64,
                        peerDeviceId = entry.peerDeviceId,
                        channelGeneration = entry.channelGeneration,
                        wsSession = this,
                    )
                registry?.register(liveConn)
                established = entry
                try {
                    onConnected(entry, this, liveConn)
                } finally {
                    withContext(NonCancellable) {
                        registry?.unregister(liveConn)
                        if (deferHttpReuseUntilFirstFrame) {
                            sessionRegistry.removeSession(entry.sessionIdB64)
                        }
                    }
                }
            }
            established ?: error("WS v4 connection ended before establishing session")
        }
}

private data class WsV4EndpointTarget(
    val host: String,
    val port: Int,
)

private fun parseWsV4Endpoint(endpoint: String): WsV4EndpointTarget? {
    var value = endpoint.trim()
    val schemeIndex = value.indexOf("://")
    if (schemeIndex >= 0) value = value.substring(schemeIndex + 3)
    value = value.substringBefore('/').substringBefore('?').substringBefore('#')
    if (value.startsWith('[')) {
        val close = value.indexOf(']')
        if (close <= 1 || close + 2 > value.length || value[close + 1] != ':') return null
        return value.substring(1, close).takeIf { it.isNotBlank() }?.let { host ->
            value.substring(close + 2).toIntOrNull()?.takeIf { it in 1..65_535 }?.let { port ->
                WsV4EndpointTarget(host, port)
            }
        }
    }
    val separator = value.lastIndexOf(':')
    if (separator <= 0 || separator == value.lastIndex) return null
    val host = value.substring(0, separator).takeIf { it.isNotBlank() } ?: return null
    val port = value.substring(separator + 1).toIntOrNull()?.takeIf { it in 1..65_535 } ?: return null
    return if (host.count { it == ':' } > 0) null else WsV4EndpointTarget(host, port)
}

private fun decodeHeadHashes(headHashesJson: String): List<String> =
    runCatching {
        Json { ignoreUnknownKeys = true }.decodeFromString<List<String>>(headHashesJson)
    }.getOrDefault(emptyList())

internal data class ParsedEncryptedWsV4Frame(
    val frameType: Byte,
    val frameSeq: Long,
    val ciphertext: ByteArray,
)

internal fun encodeEncryptedWsV4WireFrame(
    frameType: Byte,
    frameSeq: Long,
    ciphertext: ByteArray,
): ByteArray {
    val out = ByteArray(1 + 8 + ciphertext.size)
    out[0] = frameType
    for (i in 0 until 8) {
        out[1 + i] = ((frameSeq ushr (56 - i * 8)) and 0xFF).toByte()
    }
    ciphertext.copyInto(out, destinationOffset = 9)
    return out
}

internal fun parseEncryptedWsV4WireFrame(bytes: ByteArray): ParsedEncryptedWsV4Frame? {
    if (bytes.size < 1 + 8 + 16) return null
    val frameType = bytes[0]
    var seq = 0L
    for (i in 0 until 8) {
        seq = (seq shl 8) or (bytes[1 + i].toLong() and 0xFF)
    }
    val ciphertext = bytes.copyOfRange(9, bytes.size)
    return ParsedEncryptedWsV4Frame(frameType, seq, ciphertext)
}

suspend fun sendEncryptedWsV4Frame(
    crypto: SyncV4CryptoGateway,
    sessionRegistry: L1SessionRegistry,
    conn: WsV4ActiveConnections.LiveWsV4Connection,
    sessionHandle: Long,
    frameType: Byte,
    plaintext: ByteArray,
): Result<Long> =
    runCatching {
        val codecs = getCodecsUtils()
        conn.sendMutex.withLock {
            val sealed =
                crypto
                    .l1WsSeal(
                        buildJsonObject {
                            put("sessionHandle", sessionHandle)
                            put("frameType", frameType.toInt() and 0xFF)
                            put("plaintextB64", codecs.base64Encode(plaintext))
                        }.toString(),
                    ).getOrThrow()
            val frameSeq = sealed["frameSeq"]!!.jsonPrimitive.long
            val ciphertext = codecs.base64Decode(sealed["ciphertextB64"]!!.jsonPrimitive.content)
            val wireBytes = encodeEncryptedWsV4WireFrame(frameType, frameSeq, ciphertext)
            conn.wsSession.send(Frame.Binary(true, wireBytes))
            sessionRegistry.recordFrameUse(conn.sessionIdB64)
            frameSeq
        }
    }

private suspend fun processIncomingWsV4PasteEnvelope(
    crypto: SyncV4CryptoGateway,
    syncGroupService: SyncGroupService,
    dedupGate: SyncEventDedupGate,
    peerDeviceId: String,
    allowReceive: Boolean,
    envelope: SyncEventEnvelope,
    onReceivePasteEnvelope: suspend (String, SyncEventEnvelope) -> SyncV4PasteReceiveOutcome,
    onEnvelopeAcceptedForRelay: (suspend (String, SyncEventEnvelope) -> Unit)?,
    asyncRelayDispatcher: ((suspend () -> Unit) -> Unit)? = null,
): V4PasteAckResponse? {
    if (!allowReceive) return null
    val activeGroup = syncGroupService.getActiveGroup()
    if (envelope.groupId != activeGroup.groupId) {
        return V4PasteAckResponse(
            status = "REJECTED",
            eventId = envelope.eventId,
            errorCode = "GROUP_ID_MISMATCH",
        )
    }
    val hopResp =
        crypto
            .validateHopPath(
                buildJsonObject {
                    put("localDeviceId", activeGroup.localDeviceId)
                    put("hopPath", buildJsonArray { envelope.hopPath.forEach { add(it) } })
                }.toString(),
            ).getOrNull()
    val verdict = hopResp?.get("verdict")?.jsonPrimitive?.contentOrNull
    if (verdict == "LoopDetected" || verdict == "InvalidHopId") {
        return V4PasteAckResponse(
            status = "DUPLICATE_ACK",
            eventId = envelope.eventId,
            message = "Suppressed hopPath loop",
        )
    }
    return when (dedupGate.tryAcquireIncoming(envelope)) {
        DedupDecision.DUPLICATE_ACK ->
            V4PasteAckResponse(status = "DUPLICATE_ACK", eventId = envelope.eventId)
        DedupDecision.EXPIRED_REPLAY ->
            V4PasteAckResponse(
                status = "EXPIRED_REPLAY",
                eventId = envelope.eventId,
                errorCode = "EXPIRED_REPLAY",
            )
        DedupDecision.INVALID_SEQ ->
            V4PasteAckResponse(
                status = "INVALID_SEQ",
                eventId = envelope.eventId,
                errorCode = "INVALID_SEQ",
            )
        DedupDecision.ACCEPTED -> {
            val receiveResult = runCatching { onReceivePasteEnvelope(peerDeviceId, envelope) }
            if (receiveResult.isFailure) {
                val err = receiveResult.exceptionOrNull()
                dedupGate.releaseInFlight(envelope)
                if (err is CancellationException) throw err
                V4PasteAckResponse(
                    status = "ERROR",
                    eventId = envelope.eventId,
                    errorCode = "PASTE_RECEIVE_FAILED",
                )
            } else {
                val out = receiveResult.getOrThrow()
                when (
                    dedupGate.commitProcessed(
                        envelope = envelope,
                        pasteDataId = out.pasteDataId,
                        transferState = out.transferState,
                        manifestJson = out.manifestJson,
                    )
                ) {
                    DedupDecision.ACCEPTED -> {
                        if (onEnvelopeAcceptedForRelay != null) {
                            val relayTask: suspend () -> Unit = {
                                runCatching { onEnvelopeAcceptedForRelay(peerDeviceId, envelope) }
                                    .onFailure { err ->
                                        if (err is CancellationException) throw err
                                        logger.warn(err) {
                                            "Failed relaying WS SyncEventEnvelope ${envelope.eventId}"
                                        }
                                    }
                            }
                            if (asyncRelayDispatcher != null) {
                                asyncRelayDispatcher(relayTask)
                            } else {
                                relayTask()
                            }
                        }
                        V4PasteAckResponse(status = "ACCEPTED", eventId = envelope.eventId)
                    }
                    DedupDecision.DUPLICATE_ACK ->
                        V4PasteAckResponse(status = "DUPLICATE_ACK", eventId = envelope.eventId)
                    DedupDecision.EXPIRED_REPLAY ->
                        V4PasteAckResponse(
                            status = "EXPIRED_REPLAY",
                            eventId = envelope.eventId,
                            errorCode = "EXPIRED_REPLAY",
                        )
                    DedupDecision.INVALID_SEQ ->
                        V4PasteAckResponse(
                            status = "ERROR",
                            eventId = envelope.eventId,
                            errorCode = "PASTE_COMMIT_FAILED",
                        )
                }
            }
        }
    }
}

private suspend fun handleWsV4PasteCatchupReq(
    crypto: SyncV4CryptoGateway,
    syncGroupService: SyncGroupService,
    sessionRegistry: L1SessionRegistry,
    conn: LiveWsV4Connection,
    sessionHandle: Long,
    peerDeviceId: String,
    allowSend: Boolean,
    plaintext: ByteArray,
    json: Json,
    onBuildCatchupPage: (
        suspend (peerDeviceId: String, request: WsV4PasteCatchupReqPayload) -> WsV4CatchupPage
    )?,
) {
    if (!allowSend || onBuildCatchupPage == null) return
    val req =
        runCatching {
            json.decodeFromString<WsV4PasteCatchupReqPayload>(plaintext.decodeToString())
        }.getOrNull() ?: return
    if (req.groupId != syncGroupService.getActiveGroup().groupId) return
    val page =
        runCatching { onBuildCatchupPage(peerDeviceId, req) }
            .getOrElse { err ->
                if (err is CancellationException) throw err
                logger.warn(err) { "Failed building catch-up page for $peerDeviceId" }
                return
            }
    val lastIndex = page.envelopes.lastIndex
    page.envelopes.forEachIndexed { index, env ->
        val sent =
            sendEncryptedWsV4Frame(
                crypto = crypto,
                sessionRegistry = sessionRegistry,
                conn = conn,
                sessionHandle = sessionHandle,
                frameType = WsV4FrameType.PASTE_CATCHUP_RESP,
                plaintext =
                    json
                        .encodeToString(
                            WsV4PasteCatchupRespPayload(
                                groupId = req.groupId,
                                envelope = env,
                                hasMore = page.hasMore && index == lastIndex,
                            ),
                        ).encodeToByteArray(),
            )
        if (sent.isFailure) return
    }
}

private suspend fun handleWsV4FileChunkReq(
    crypto: SyncV4CryptoGateway,
    syncGroupService: SyncGroupService,
    sessionRegistry: L1SessionRegistry,
    conn: LiveWsV4Connection,
    sessionHandle: Long,
    peerDeviceId: String,
    plaintext: ByteArray,
    json: Json,
    onPullFile: (suspend (peerDeviceId: String, requestJson: String, chunkIndex: Int) -> ByteArray?)?,
) {
    val req =
        runCatching {
            json.decodeFromString<WsV4FileChunkReqPayload>(plaintext.decodeToString())
        }.getOrNull() ?: return
    val member =
        syncGroupService
            .getActiveMembers()
            .firstOrNull {
                it.deviceId == peerDeviceId && it.state == GroupMemberRecord.STATE_ACTIVE
            }
    if (member == null || !member.allowSend || onPullFile == null) {
        sendWsV4BinaryPullResponse(
            crypto = crypto,
            sessionRegistry = sessionRegistry,
            conn = conn,
            sessionHandle = sessionHandle,
            frameType = WsV4FrameType.FILE_CHUNK_RESP,
            requestId = req.requestId,
            data = null,
            error = true,
        )
        return
    }
    val pullResult = runCatching { onPullFile(peerDeviceId, req.pullRequestJson, req.chunkIndex) }
    if (pullResult.isFailure) {
        val err = pullResult.exceptionOrNull()
        if (err is CancellationException) throw err
        logger.warn(err) { "WS FILE_CHUNK_REQ failed for ${req.requestId} from $peerDeviceId" }
        sendWsV4BinaryPullResponse(
            crypto = crypto,
            sessionRegistry = sessionRegistry,
            conn = conn,
            sessionHandle = sessionHandle,
            frameType = WsV4FrameType.FILE_CHUNK_RESP,
            requestId = req.requestId,
            data = null,
            error = true,
        )
    } else {
        sendWsV4BinaryPullResponse(
            crypto = crypto,
            sessionRegistry = sessionRegistry,
            conn = conn,
            sessionHandle = sessionHandle,
            frameType = WsV4FrameType.FILE_CHUNK_RESP,
            requestId = req.requestId,
            data = pullResult.getOrNull(),
            error = false,
        )
    }
}

private suspend fun handleWsV4IconReq(
    crypto: SyncV4CryptoGateway,
    syncGroupService: SyncGroupService,
    sessionRegistry: L1SessionRegistry,
    conn: LiveWsV4Connection,
    sessionHandle: Long,
    peerDeviceId: String,
    plaintext: ByteArray,
    json: Json,
    onPullIcon: (suspend (peerDeviceId: String, source: String, originDeviceId: String?) -> ByteArray?)?,
) {
    val req =
        runCatching {
            json.decodeFromString<WsV4IconReqPayload>(plaintext.decodeToString())
        }.getOrNull() ?: return
    val member =
        syncGroupService
            .getActiveMembers()
            .firstOrNull {
                it.deviceId == peerDeviceId && it.state == GroupMemberRecord.STATE_ACTIVE
            }
    if (member == null || !member.allowSend || onPullIcon == null) {
        sendWsV4BinaryPullResponse(
            crypto = crypto,
            sessionRegistry = sessionRegistry,
            conn = conn,
            sessionHandle = sessionHandle,
            frameType = WsV4FrameType.ICON_RESP,
            requestId = req.requestId,
            data = null,
            error = true,
        )
        return
    }
    val originDeviceId = req.originDeviceId?.trim()?.takeIf { it.isNotBlank() }
    val pullResult =
        runCatching {
            if (req.source.isBlank()) null else onPullIcon(peerDeviceId, req.source, originDeviceId)
        }
    if (pullResult.isFailure) {
        val err = pullResult.exceptionOrNull()
        if (err is CancellationException) throw err
        logger.warn(err) { "WS ICON_REQ failed for ${req.requestId} from $peerDeviceId" }
        sendWsV4BinaryPullResponse(
            crypto = crypto,
            sessionRegistry = sessionRegistry,
            conn = conn,
            sessionHandle = sessionHandle,
            frameType = WsV4FrameType.ICON_RESP,
            requestId = req.requestId,
            data = null,
            error = true,
        )
    } else {
        sendWsV4BinaryPullResponse(
            crypto = crypto,
            sessionRegistry = sessionRegistry,
            conn = conn,
            sessionHandle = sessionHandle,
            frameType = WsV4FrameType.ICON_RESP,
            requestId = req.requestId,
            data = pullResult.getOrNull(),
            error = false,
        )
    }
}

suspend fun receiveEncryptedWsV4Frame(
    crypto: SyncV4CryptoGateway,
    sessionHandle: Long,
    incoming: ReceiveChannel<Frame>,
    onCloseFrame: ((CloseReason?) -> Unit)? = null,
): Pair<Byte, ByteArray>? {
    val raw = receiveBinaryPayload(incoming, onCloseFrame) ?: return null
    val parsed = parseEncryptedWsV4WireFrame(raw) ?: error("Malformed encrypted WS v4 frame")
    val codecs = getCodecsUtils()
    val opened =
        crypto
            .l1WsOpen(
                buildJsonObject {
                    put("sessionHandle", sessionHandle)
                    put("frameType", parsed.frameType.toInt() and 0xFF)
                    put("frameSeq", parsed.frameSeq)
                    put("ciphertextB64", codecs.base64Encode(parsed.ciphertext))
                }.toString(),
            ).getOrThrow()
    val plaintext = codecs.base64Decode(opened["plaintextB64"]!!.jsonPrimitive.content)
    return parsed.frameType to plaintext
}

private suspend fun receiveBinaryPayload(
    incoming: ReceiveChannel<Frame>,
    onCloseFrame: ((CloseReason?) -> Unit)? = null,
): ByteArray? {
    while (true) {
        val received = incoming.receiveCatching()
        if (received.isClosed) return null
        when (val frame = received.getOrNull()) {
            is Frame.Binary -> return frame.readBytes()
            is Frame.Close -> {
                onCloseFrame?.invoke(frame.readReason())
                return null
            }
            else -> continue
        }
    }
}

private fun collectKnownActivePeerEndpoints(
    activeMembers: List<GroupMemberRecord>,
    localDeviceId: String,
    excludePeerId: String,
    gossipEndpointProvider: GossipEndpointProvider?,
    channelArbiter: PeerChannelArbiterService?,
): Map<String, List<String>> {
    val gossipMap = gossipEndpointProvider?.snapshotEndpoints().orEmpty()
    val activeChannels = channelArbiter?.activeChannels?.value.orEmpty()
    val result = LinkedHashMap<String, List<String>>()
    activeMembers.forEach { member ->
        val memberId = member.deviceId
        if (member.state != GroupMemberRecord.STATE_ACTIVE ||
            memberId == localDeviceId ||
            memberId == excludePeerId
        ) {
            return@forEach
        }
        val combined =
            buildList {
                activeChannels[memberId]?.endpoint?.takeIf { it.isNotBlank() }?.let { add(it) }
                gossipMap[memberId].orEmpty().forEach { ep -> if (ep.isNotBlank()) add(ep) }
            }.distinct()
        if (combined.isNotEmpty()) {
            result[memberId] = combined
        }
    }
    return result
}

private const val WS_V4_HANDSHAKE_TIMEOUT_MS: Long = 10_000L
private const val MAX_CATCHUP_PAGES: Int = 20
private const val WS_V4_MAX_CONCURRENT_ASYNC_TASKS: Int = 4
private const val WS_V4_SHUTDOWN_JOIN_TIMEOUT_MS: Long = 2_000L
