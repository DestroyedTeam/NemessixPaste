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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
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
        reason: String = "Peer revoked or session evicted",
    ) {
        val conns =
            mutex.withLock {
                sessionsByPeer.remove(peerDeviceId)?.toList().orEmpty()
            }
        conns.forEach { conn ->
            runCatching {
                conn.wsSession.close(CloseReason(CloseReason.Codes.VIOLATED_POLICY, reason))
            }
        }
    }

    suspend fun getPrimaryConnection(peerDeviceId: String): LiveWsV4Connection? =
        mutex.withLock {
            sessionsByPeer[peerDeviceId]?.maxByOrNull { it.channelGeneration }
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
) {
    val json =
        Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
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

            // -----------------------------------------------------------------
            // Step 2: Encrypted L1 WebSocket frame loop
            // -----------------------------------------------------------------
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
                        if (payload != null && payload.deviceId == sessionEntry.peerDeviceId) {
                            gossipEndpointProvider?.recordAnnouncedEndpoints(payload.deviceId, payload.endpoints)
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
                        if (envelope != null && peerMember.allowReceive) {
                            val ack =
                                when (dedupGate.tryAcquireIncoming(envelope)) {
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
                                        val res =
                                            runCatching {
                                                onReceivePasteEnvelope(sessionEntry.peerDeviceId, envelope)
                                            }
                                        if (res.isSuccess) {
                                            val out = res.getOrThrow()
                                            dedupGate.commitProcessed(
                                                envelope = envelope,
                                                pasteDataId = out.pasteDataId,
                                                transferState = out.transferState,
                                                manifestJson = out.manifestJson,
                                            )
                                            V4PasteAckResponse(status = "ACCEPTED", eventId = envelope.eventId)
                                        } else {
                                            dedupGate.releaseInFlight(envelope)
                                            V4PasteAckResponse(
                                                status = "ERROR",
                                                eventId = envelope.eventId,
                                                errorCode = "PASTE_RECEIVE_FAILED",
                                            )
                                        }
                                    }
                                }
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

                    else -> {
                        logger.debug {
                            "Ignoring unknown WS v4 frameType=${parsed.frameType} from ${sessionEntry.peerDeviceId}"
                        }
                    }
                }
            }
        } finally {
            activeConnections.unregister(liveConn)
            logger.info {
                "WS v4 disconnected: peer=${sessionEntry.peerDeviceId} gen=${sessionEntry.channelGeneration}"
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
                        val msg3Bytes = codecs.base64Decode(step2["msg3B64"]!!.jsonPrimitive.content)
                        send(Frame.Binary(true, byteArrayOf(WsV4FrameType.HANDSHAKE_MSG3) + msg3Bytes))

                        val now = nowMs()
                        L1SessionEntry(
                            handle = step2["sessionHandle"]!!.jsonPrimitive.long,
                            sessionIdB64 = step2["sessionIdB64"]!!.jsonPrimitive.content,
                            peerDeviceId = step2["peerDeviceId"]!!.jsonPrimitive.content,
                            channelGeneration = step2["channelGeneration"]!!.jsonPrimitive.long,
                            isInitiator = true,
                            createdAtMs = now,
                            lastUsedAtMs = now,
                            frameCount = 0L,
                            peerActiveKeyEpoch = step2["peerActiveKeyEpoch"]!!.jsonPrimitive.long,
                            peerHeadHashes =
                                step2["peerHeadHashes"]?.jsonArray?.map { it.jsonPrimitive.content }.orEmpty(),
                        )
                    } finally {
                        if (!handleConsumed) {
                            crypto.handleClose(initHandle)
                        }
                    }

                sessionRegistry.register(entry)
                established = entry
                onConnected(entry, this)
            }
            established ?: error("WS v4 connection ended before establishing session")
        }
}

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

suspend fun receiveEncryptedWsV4Frame(
    crypto: SyncV4CryptoGateway,
    sessionHandle: Long,
    incoming: ReceiveChannel<Frame>,
): Pair<Byte, ByteArray>? {
    val raw = receiveBinaryPayload(incoming) ?: return null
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

private suspend fun receiveBinaryPayload(incoming: ReceiveChannel<Frame>): ByteArray? {
    for (frame in incoming) {
        when (frame) {
            is Frame.Binary -> return frame.readBytes()
            is Frame.Close -> return null
            else -> continue
        }
    }
    return null
}

private const val WS_V4_HANDSHAKE_TIMEOUT_MS: Long = 10_000L
