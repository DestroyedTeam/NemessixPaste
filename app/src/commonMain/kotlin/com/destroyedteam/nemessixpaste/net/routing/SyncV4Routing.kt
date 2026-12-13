package com.destroyedteam.nemessixpaste.net.routing

import com.destroyedteam.nemessixpaste.db.syncgroup.GroupMemberRecord
import com.destroyedteam.nemessixpaste.db.syncgroup.PasteEventIndexRecord
import com.destroyedteam.nemessixpaste.syncv4.crypto.SyncV4CryptoGateway
import com.destroyedteam.nemessixpaste.syncv4.dedup.DedupDecision
import com.destroyedteam.nemessixpaste.syncv4.dedup.SyncEventDedupGate
import com.destroyedteam.nemessixpaste.syncv4.group.PeerGossipRosterTransport
import com.destroyedteam.nemessixpaste.syncv4.group.RosterSyncRequest
import com.destroyedteam.nemessixpaste.syncv4.group.RosterSyncResponse
import com.destroyedteam.nemessixpaste.syncv4.group.SyncGroupService
import com.destroyedteam.nemessixpaste.syncv4.l1.L1HandshakeRequest
import com.destroyedteam.nemessixpaste.syncv4.l1.L1HandshakeResponse
import com.destroyedteam.nemessixpaste.syncv4.l1.L1HttpCryptoHelper
import com.destroyedteam.nemessixpaste.syncv4.l1.L1HttpHeaders
import com.destroyedteam.nemessixpaste.syncv4.l1.L1SessionEntry
import com.destroyedteam.nemessixpaste.syncv4.l1.L1SessionLookup
import com.destroyedteam.nemessixpaste.syncv4.l1.L1SessionRegistry
import com.destroyedteam.nemessixpaste.syncv4.l1.V4PasteAckResponse
import com.destroyedteam.nemessixpaste.syncv4.l1.V4ProbeRequest
import com.destroyedteam.nemessixpaste.syncv4.l1.V4ProbeResponse
import com.destroyedteam.nemessixpaste.syncv4.model.SyncEventEnvelope
import com.destroyedteam.nemessixpaste.syncv4.pairing.DefaultPairingV4Coordinator
import com.destroyedteam.nemessixpaste.syncv4.pairing.PairingV4AckRequest
import com.destroyedteam.nemessixpaste.syncv4.pairing.PairingV4ErrorBody
import com.destroyedteam.nemessixpaste.syncv4.pairing.PairingV4HelloRequest
import com.destroyedteam.nemessixpaste.syncv4.pairing.PairingV4VerifyRequest
import com.destroyedteam.nemessixpaste.syncv4.routing.PeerChannelArbiterService
import com.destroyedteam.nemessixpaste.utils.DateUtils
import com.destroyedteam.nemessixpaste.utils.getCodecsUtils
import dev.whyoleg.cryptography.random.CryptographyRandom
import io.github.oshai.kotlinlogging.KotlinLogging
import io.ktor.http.*
import io.ktor.server.application.*
import io.ktor.server.plugins.*
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put

private val logger = KotlinLogging.logger("SyncV4Routing")

data class SyncV4PasteReceiveOutcome(
    val pasteDataId: Long? = null,
    val transferState: String = PasteEventIndexRecord.TRANSFER_STATE_COMPLETE,
    val manifestJson: String? = null,
)

@Serializable
data class GroupMergeHttpRequest(
    val remoteGroupId: String,
    val remoteEventsJson: List<String>,
    val remoteCoSignerDeviceId: String,
    val remoteCoSignerSignPubB64: String,
    val remoteCoSignatureB64: String,
    val winnerGroupId: String? = null,
)

@Serializable
data class GroupMergeHttpResponse(
    val ok: Boolean,
    val groupId: String? = null,
    val activeKeyEpoch: Long? = null,
    val errorCode: String? = null,
    val message: String? = null,
)

@Serializable
data class LegacyUpgradeHttpRequest(
    val legacyAppInstanceId: String,
    val phase: Int,
    val ciphertextB64: String,
)

@Serializable
data class LegacyUpgradeHttpResponse(
    val ok: Boolean,
    val ciphertextB64: String? = null,
    val errorCode: String? = null,
    val message: String? = null,
)

@Serializable
data class PairingMergeExchangeRequest(
    val sessionId: String,
    val senderDeviceId: String,
    val ciphertextB64: String,
)

@Serializable
data class PairingMergeExchangeResponse(
    val ok: Boolean,
    val ciphertextB64: String? = null,
    val errorCode: String? = null,
    val message: String? = null,
)

@Serializable
private data class L1ErrorJson(
    val ok: Boolean = false,
    val errorCode: String,
    val message: String,
)

private data class L1PlaintextResponse(
    val httpStatus: Int,
    val bodyBytes: ByteArray,
    val contentType: String = "application/json",
)

/**
 * Mounts all SyncGroup v4 HTTP endpoints on Ktor [Routing] (RFC-004 v2.1 §§2.5, 3, 4):
 * - Unauthenticated Pairing v4: `/sync/v4/pairing/{info,hello,verify,ack}`
 * - Legacy v2/v3 -> SyncGroup v4 JoinIntent exchange: `POST /sync/v4/legacy/upgrade`
 * - Stateless Ed25519 challenge-response probe: `POST /sync/v4/probe` (zero PII/clipboard)
 * - 1.5-RTT Noise_XX L1 handshake: `POST /sync/v4/session/handshake`
 * - 100% Mandatory L1 AEAD routes (every response wrapped with `l1HttpSealResponse` + echo headers + `X-NP-Resp-Mac`):
 *   - `POST /sync/v4/paste` (mounts `SyncEventDedupGate` BEFORE `onReceivePasteEnvelope`)
 *   - `GET /sync/v4/pull/pasteBatch`
 *   - `POST /sync/v4/pull/file`
 *   - `GET /sync/v4/pull/icon/{source}`
 *   - `POST /sync/v4/roster/sync`
 *   - `POST /sync/v4/group/merge`
 */
fun Routing.syncV4Routing(
    crypto: SyncV4CryptoGateway,
    syncGroupService: SyncGroupService,
    sessionRegistry: L1SessionRegistry,
    pairingCoordinator: DefaultPairingV4Coordinator,
    dedupGate: SyncEventDedupGate,
    channelArbiter: PeerChannelArbiterService? = null,
    onReceivePasteEnvelope: suspend (peerDeviceId: String, envelope: SyncEventEnvelope) -> SyncV4PasteReceiveOutcome =
        { _, _ -> SyncV4PasteReceiveOutcome() },
    onPullPasteBatch: suspend (peerDeviceId: String, createTime: Long?, limit: Long) -> ByteArray =
        { _, _, _ -> "[]".encodeToByteArray() },
    onPullFile: suspend (peerDeviceId: String, requestJson: String, chunkIndex: Int) -> ByteArray? =
        { _, _, _ -> null },
    onPullIcon: suspend (peerDeviceId: String, source: String, originDeviceId: String?) -> ByteArray? =
        { _, _, _ -> null },
    onRosterSync: (suspend (peerDeviceId: String, request: RosterSyncRequest) -> RosterSyncResponse)? = null,
    onGroupMerge: (suspend (peerDeviceId: String, request: GroupMergeHttpRequest) -> GroupMergeHttpResponse)? = null,
    onLegacyUpgradeRequest: (
        suspend (sourceIp: String, request: LegacyUpgradeHttpRequest) -> LegacyUpgradeHttpResponse
    )? = null,
    onPairingMergeExchange: (
        suspend (sourceIp: String, request: PairingMergeExchangeRequest) -> PairingMergeExchangeResponse
    )? = null,
    nowMs: () -> Long = { DateUtils.nowEpochMilliseconds() },
    onEnvelopeAcceptedForRelay: (
        suspend (sourcePeerDeviceId: String, envelope: SyncEventEnvelope) -> Unit
    )? = null,
) {
    val codecs = getCodecsUtils()
    val json =
        Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

    // -------------------------------------------------------------------------
    // 1. Pairing v4 routes (SPAKE2-P256 2-RTT)
    // -------------------------------------------------------------------------

    get("/sync/v4/pairing/info") {
        val resp = pairingCoordinator.handleInfo()
        call.respondText(
            text = resp.bodyJson,
            contentType = ContentType.Application.Json,
            status = HttpStatusCode.fromValue(resp.httpStatus),
        )
    }

    post("/sync/v4/pairing/hello") {
        val raw = runCatching { call.receiveText() }.getOrNull()
        val req = raw?.let { runCatching { json.decodeFromString<PairingV4HelloRequest>(it) }.getOrNull() }
        if (req == null) {
            call.respondText(
                text =
                    json.encodeToString(
                        PairingV4ErrorBody(errorCode = "PAIRING_BAD_REQUEST", message = "Invalid /hello JSON"),
                    ),
                contentType = ContentType.Application.Json,
                status = HttpStatusCode.BadRequest,
            )
            return@post
        }
        val sourceIp = runCatching { call.request.origin.remoteAddress }.getOrDefault("unknown")
        val resp = pairingCoordinator.handleHello(sourceIp, req)
        call.respondText(
            text = resp.bodyJson,
            contentType = ContentType.Application.Json,
            status = HttpStatusCode.fromValue(resp.httpStatus),
        )
    }

    post("/sync/v4/pairing/verify") {
        val raw = runCatching { call.receiveText() }.getOrNull()
        val req = raw?.let { runCatching { json.decodeFromString<PairingV4VerifyRequest>(it) }.getOrNull() }
        if (req == null) {
            call.respondText(
                text =
                    json.encodeToString(
                        PairingV4ErrorBody(errorCode = "PAIRING_BAD_REQUEST", message = "Invalid /verify JSON"),
                    ),
                contentType = ContentType.Application.Json,
                status = HttpStatusCode.BadRequest,
            )
            return@post
        }
        val sourceIp = runCatching { call.request.origin.remoteAddress }.getOrDefault("unknown")
        val resp = pairingCoordinator.handleVerify(sourceIp, req)
        call.respondText(
            text = resp.bodyJson,
            contentType = ContentType.Application.Json,
            status = HttpStatusCode.fromValue(resp.httpStatus),
        )
    }

    post("/sync/v4/pairing/ack") {
        val raw = runCatching { call.receiveText() }.getOrNull()
        val req = raw?.let { runCatching { json.decodeFromString<PairingV4AckRequest>(it) }.getOrNull() }
        if (req == null) {
            call.respondText(
                text =
                    json.encodeToString(
                        PairingV4ErrorBody(errorCode = "PAIRING_BAD_REQUEST", message = "Invalid /ack JSON"),
                    ),
                contentType = ContentType.Application.Json,
                status = HttpStatusCode.BadRequest,
            )
            return@post
        }
        val resp = pairingCoordinator.handleAck(req)
        call.respondText(
            text = resp.bodyJson,
            contentType = ContentType.Application.Json,
            status = HttpStatusCode.fromValue(resp.httpStatus),
        )
    }

    post("/sync/v4/pairing/merge") {
        val raw =
            when (val body = readBoundedRequestText(call, MAX_CONTROL_PLANE_BODY_BYTES)) {
                is BoundedRequestBody.Ok -> body.text
                BoundedRequestBody.TooLarge -> {
                    call.respondText(
                        text =
                            json.encodeToString(
                                PairingMergeExchangeResponse(
                                    ok = false,
                                    errorCode = "PAIRING_MERGE_PAYLOAD_TOO_LARGE",
                                    message = "Pairing merge request exceeds $MAX_CONTROL_PLANE_BODY_BYTES bytes",
                                ),
                            ),
                        contentType = ContentType.Application.Json,
                        status = HttpStatusCode.PayloadTooLarge,
                    )
                    return@post
                }
                BoundedRequestBody.ReadError -> null
            }
        val req = raw?.let { runCatching { json.decodeFromString<PairingMergeExchangeRequest>(it) }.getOrNull() }
        if (req == null || req.sessionId.isBlank() || req.senderDeviceId.isBlank() || req.ciphertextB64.isBlank()) {
            call.respondText(
                text =
                    json.encodeToString(
                        PairingMergeExchangeResponse(
                            ok = false,
                            errorCode = "PAIRING_MERGE_UNAUTHORIZED",
                            message = "Authenticated encrypted /sync/v4/pairing/merge envelope required",
                        ),
                    ),
                contentType = ContentType.Application.Json,
                status = HttpStatusCode.Unauthorized,
            )
            return@post
        }
        val handler = onPairingMergeExchange
        if (handler == null) {
            call.respondText(
                text =
                    json.encodeToString(
                        PairingMergeExchangeResponse(
                            ok = false,
                            errorCode = "PAIRING_MERGE_NOT_CONFIGURED",
                            message = "Dual-admin pairing merge handler is not configured on this peer",
                        ),
                    ),
                contentType = ContentType.Application.Json,
                status = HttpStatusCode.NotImplemented,
            )
            return@post
        }
        val sourceIp = runCatching { call.request.origin.remoteAddress }.getOrDefault("unknown")
        val resp =
            runCatching { handler(sourceIp, req) }.getOrElse { err ->
                logger.error(err) { "Unhandled error in POST /sync/v4/pairing/merge from $sourceIp" }
                PairingMergeExchangeResponse(
                    ok = false,
                    errorCode = "PAIRING_MERGE_INTERNAL_ERROR",
                    message = err.message ?: "Group merge exchange failed",
                )
            }
        val status =
            when {
                resp.ok -> HttpStatusCode.OK
                resp.errorCode == "PAIRING_MERGE_UNAUTHORIZED" -> HttpStatusCode.Unauthorized
                resp.errorCode == "PAIRING_MERGE_FORBIDDEN" ||
                    resp.errorCode == DefaultPairingV4Coordinator.CODE_MERGE_AWAITING_PEER_APPROVAL ->
                    HttpStatusCode.Forbidden
                resp.errorCode == "PAIRING_MERGE_CONFLICT" -> HttpStatusCode.Conflict
                resp.errorCode == "PAIRING_MERGE_INTERNAL_ERROR" -> HttpStatusCode.InternalServerError
                else -> HttpStatusCode.BadRequest
            }
        call.respondText(
            text = json.encodeToString(resp),
            contentType = ContentType.Application.Json,
            status = status,
        )
    }

    // -------------------------------------------------------------------------
    // 1b. Legacy v2/v3 -> SyncGroup v4 signed JoinIntent exchange (M1B-G-06, R2-P0-02)
    // -------------------------------------------------------------------------

    post("/sync/v4/legacy/upgrade") {
        val raw =
            when (val body = readBoundedRequestText(call, MAX_CONTROL_PLANE_BODY_BYTES)) {
                is BoundedRequestBody.Ok -> body.text
                BoundedRequestBody.TooLarge -> {
                    call.respondText(
                        text =
                            json.encodeToString(
                                LegacyUpgradeHttpResponse(
                                    ok = false,
                                    errorCode = "LEGACY_UPGRADE_PAYLOAD_TOO_LARGE",
                                    message = "Legacy upgrade request exceeds $MAX_CONTROL_PLANE_BODY_BYTES bytes",
                                ),
                            ),
                        contentType = ContentType.Application.Json,
                        status = HttpStatusCode.PayloadTooLarge,
                    )
                    return@post
                }
                BoundedRequestBody.ReadError -> null
            }
        val req = raw?.let { runCatching { json.decodeFromString<LegacyUpgradeHttpRequest>(it) }.getOrNull() }
        if (req == null || req.legacyAppInstanceId.isBlank() || req.ciphertextB64.isBlank() || req.phase !in 1..2) {
            call.respondText(
                text =
                    json.encodeToString(
                        LegacyUpgradeHttpResponse(
                            ok = false,
                            errorCode = "LEGACY_UPGRADE_UNAUTHORIZED",
                            message = "Authenticated encrypted /sync/v4/legacy/upgrade envelope required",
                        ),
                    ),
                contentType = ContentType.Application.Json,
                status = HttpStatusCode.Unauthorized,
            )
            return@post
        }
        val handler = onLegacyUpgradeRequest
        if (handler == null) {
            call.respondText(
                text =
                    json.encodeToString(
                        LegacyUpgradeHttpResponse(
                            ok = false,
                            errorCode = "LEGACY_UPGRADE_NOT_CONFIGURED",
                            message = "Legacy v4 upgrade handler is not configured on this peer",
                        ),
                    ),
                contentType = ContentType.Application.Json,
                status = HttpStatusCode.NotImplemented,
            )
            return@post
        }
        val sourceIp = runCatching { call.request.origin.remoteAddress }.getOrDefault("unknown")
        val resp =
            runCatching { handler(sourceIp, req) }.getOrElse { err ->
                logger.error(err) { "Unhandled error in POST /sync/v4/legacy/upgrade from $sourceIp" }
                LegacyUpgradeHttpResponse(
                    ok = false,
                    errorCode = "LEGACY_UPGRADE_INTERNAL_ERROR",
                    message = err.message ?: "Legacy v4 upgrade failed",
                )
            }
        val status =
            when {
                resp.ok -> HttpStatusCode.OK
                resp.errorCode == "UPGRADE_REQUIRED" -> HttpStatusCode.UpgradeRequired
                resp.errorCode == "LEGACY_UPGRADE_UNAUTHORIZED" -> HttpStatusCode.Unauthorized
                resp.errorCode == "LEGACY_UPGRADE_FORBIDDEN" ||
                    resp.errorCode == "LEGACY_UPGRADE_APPROVAL_REQUIRED" -> HttpStatusCode.Forbidden
                resp.errorCode == "LEGACY_UPGRADE_NOT_FOUND" -> HttpStatusCode.NotFound
                resp.errorCode == "LEGACY_UPGRADE_CONFLICT" -> HttpStatusCode.Conflict
                resp.errorCode == "LEGACY_UPGRADE_RATE_LIMITED" -> HttpStatusCode.TooManyRequests
                resp.errorCode == "LEGACY_UPGRADE_INTERNAL_ERROR" -> HttpStatusCode.InternalServerError
                else -> HttpStatusCode.BadRequest
            }
        call.respondText(
            text = json.encodeToString(resp),
            contentType = ContentType.Application.Json,
            status = status,
        )
    }

    // -------------------------------------------------------------------------
    // 2. Stateless Ed25519 challenge-response probe (ZERO PII / clipboard)
    // -------------------------------------------------------------------------

    post("/sync/v4/probe") {
        val raw = runCatching { call.receiveText() }.getOrNull()
        val req = raw?.let { runCatching { json.decodeFromString<V4ProbeRequest>(it) }.getOrNull() }
        if (req == null || req.probeNonceB64.isBlank() || req.probeNonceB64.length > 64) {
            call.respondText(
                text =
                    json.encodeToString(
                        L1ErrorJson(errorCode = "PROBE_INVALID_NONCE", message = "Invalid probeNonceB64"),
                    ),
                contentType = ContentType.Application.Json,
                status = HttpStatusCode.BadRequest,
            )
            return@post
        }
        val group = syncGroupService.ensureInitialized()
        val identity = syncGroupService.getLocalIdentity()
        val groupTag = L1HttpCryptoHelper.computeGroupTag(crypto, group.groupId)
        val msgB64 =
            L1HttpCryptoHelper.probeSignatureMessageB64(
                deviceId = identity.deviceId,
                groupTag = groupTag,
                probeNonceB64 = req.probeNonceB64,
            )
        val signatureB64 = crypto.ed25519Sign(identity.signSecretKeyB64, msgB64).getOrThrow()
        val response =
            V4ProbeResponse(
                deviceId = identity.deviceId,
                groupTag = groupTag,
                probeNonceB64 = req.probeNonceB64,
                signatureB64 = signatureB64,
            )
        call.respondText(
            text = json.encodeToString(response),
            contentType = ContentType.Application.Json,
            status = HttpStatusCode.OK,
        )
    }

    // -------------------------------------------------------------------------
    // 3. 1.5-RTT Noise_XX L1 Session Handshake
    // -------------------------------------------------------------------------

    post("/sync/v4/session/handshake") {
        val raw = runCatching { call.receiveText() }.getOrNull()
        val req = raw?.let { runCatching { json.decodeFromString<L1HandshakeRequest>(it) }.getOrNull() }
        if (req == null) {
            call.respondText(
                text =
                    json.encodeToString(
                        L1HandshakeResponse(
                            ok = false,
                            errorCode = "L1_HANDSHAKE_BAD_REQUEST",
                            message = "Malformed L1 handshake JSON",
                        ),
                    ),
                contentType = ContentType.Application.Json,
                status = HttpStatusCode.BadRequest,
            )
            return@post
        }

        when (req.step) {
            1 -> {
                val msg1B64 = req.msg1B64
                val channelGen = req.channelGeneration ?: 1L
                if (msg1B64.isNullOrBlank() || channelGen < 1L) {
                    call.respondText(
                        text =
                            json.encodeToString(
                                L1HandshakeResponse(
                                    ok = false,
                                    errorCode = "L1_HANDSHAKE_INVALID_STEP1",
                                    message = "msg1B64 and channelGeneration >= 1 are required",
                                ),
                            ),
                        contentType = ContentType.Application.Json,
                        status = HttpStatusCode.BadRequest,
                    )
                    return@post
                }
                val group = syncGroupService.ensureInitialized()
                val identity = syncGroupService.getLocalIdentity()
                val headHashes =
                    runCatching { json.decodeFromString<List<String>>(group.headHashesJson) }.getOrDefault(emptyList())
                val step1 =
                    crypto.l1ResponderStep1(
                        buildJsonObject {
                            put("localSignSecretB64", identity.signSecretKeyB64)
                            put("localKxSecretB64", identity.kxSecretKeyB64)
                            put("groupId", group.groupId)
                            put("channelGeneration", channelGen)
                            put("activeKeyEpoch", group.activeKeyEpoch)
                            put("headHashes", buildJsonArray { headHashes.forEach { add(it) } })
                            put("msg1B64", msg1B64)
                        }.toString(),
                    )
                if (step1.isFailure) {
                    call.respondText(
                        text =
                            json.encodeToString(
                                L1HandshakeResponse(
                                    ok = false,
                                    errorCode = "L1_HANDSHAKE_FAILED",
                                    message = step1.exceptionOrNull()?.message ?: "Responder step 1 failed",
                                ),
                            ),
                        contentType = ContentType.Application.Json,
                        status = HttpStatusCode.Unauthorized,
                    )
                    return@post
                }
                val data = step1.getOrThrow()
                val handle = data["handle"]!!.jsonPrimitive.long
                val msg2B64 = data["msg2B64"]!!.jsonPrimitive.content
                val handshakeId = L1HttpCryptoHelper.bytesToHex(CryptographyRandom.nextBytes(16))
                sessionRegistry.registerPendingHandshake(handshakeId, handle, channelGen)

                call.respondText(
                    text =
                        json.encodeToString(
                            L1HandshakeResponse(
                                ok = true,
                                handshakeId = handshakeId,
                                msg2B64 = msg2B64,
                                channelGeneration = channelGen,
                            ),
                        ),
                    contentType = ContentType.Application.Json,
                    status = HttpStatusCode.OK,
                )
            }

            2 -> {
                val handshakeId = req.handshakeId
                val msg3B64 = req.msg3B64
                if (handshakeId.isNullOrBlank() || msg3B64.isNullOrBlank()) {
                    call.respondText(
                        text =
                            json.encodeToString(
                                L1HandshakeResponse(
                                    ok = false,
                                    errorCode = "L1_HANDSHAKE_INVALID_STEP2",
                                    message = "handshakeId and msg3B64 are required",
                                ),
                            ),
                        contentType = ContentType.Application.Json,
                        status = HttpStatusCode.BadRequest,
                    )
                    return@post
                }
                val pending = sessionRegistry.takePendingHandshake(handshakeId)
                if (pending == null) {
                    call.respondText(
                        text =
                            json.encodeToString(
                                L1HandshakeResponse(
                                    ok = false,
                                    errorCode = "L1_HANDSHAKE_UNKNOWN",
                                    message = "Unknown or expired L1 handshakeId",
                                ),
                            ),
                        contentType = ContentType.Application.Json,
                        status = HttpStatusCode.Unauthorized,
                    )
                    return@post
                }
                val activeMembers = syncGroupService.getActiveMembers()
                val step2 =
                    crypto.l1ResponderStep2(
                        buildJsonObject {
                            put("handle", pending.handle)
                            put("msg3B64", msg3B64)
                            put("peers", L1HttpCryptoHelper.buildPeersJsonArray(activeMembers))
                        }.toString(),
                    )
                if (step2.isFailure) {
                    val errMsg = step2.exceptionOrNull()?.message ?: "Responder step 2 failed"
                    val code =
                        if ("L1_IDENTITY_MISMATCH" in errMsg) "L1_IDENTITY_MISMATCH" else "L1_HANDSHAKE_FAILED"
                    call.respondText(
                        text =
                            json.encodeToString(
                                L1HandshakeResponse(
                                    ok = false,
                                    errorCode = code,
                                    message = errMsg,
                                ),
                            ),
                        contentType = ContentType.Application.Json,
                        status = HttpStatusCode.Unauthorized,
                    )
                    return@post
                }
                val data = step2.getOrThrow()
                val sessionHandle = data["sessionHandle"]!!.jsonPrimitive.long
                val sessionIdB64 = data["sessionIdB64"]!!.jsonPrimitive.content
                val confirmedGen = data["channelGeneration"]!!.jsonPrimitive.long
                val peerDeviceId = data["peerDeviceId"]!!.jsonPrimitive.content
                val peerActiveKeyEpoch = data["peerActiveKeyEpoch"]!!.jsonPrimitive.long
                val peerHeadHashes = data["peerHeadHashes"]?.jsonArray?.map { it.jsonPrimitive.content }.orEmpty()
                val now = nowMs()

                sessionRegistry.register(
                    L1SessionEntry(
                        handle = sessionHandle,
                        sessionIdB64 = sessionIdB64,
                        peerDeviceId = peerDeviceId,
                        channelGeneration = confirmedGen,
                        isInitiator = false,
                        createdAtMs = now,
                        lastUsedAtMs = now,
                        frameCount = 0L,
                        peerActiveKeyEpoch = peerActiveKeyEpoch,
                        peerHeadHashes = peerHeadHashes,
                    ),
                )
                call.respondText(
                    text =
                        json.encodeToString(
                            L1HandshakeResponse(
                                ok = true,
                                sessionIdB64 = sessionIdB64,
                                channelGeneration = confirmedGen,
                            ),
                        ),
                    contentType = ContentType.Application.Json,
                    status = HttpStatusCode.OK,
                )
            }

            else -> {
                call.respondText(
                    text =
                        json.encodeToString(
                            L1HandshakeResponse(
                                ok = false,
                                errorCode = "L1_HANDSHAKE_INVALID_STEP",
                                message = "Unsupported handshake step=${req.step}",
                            ),
                        ),
                    contentType = ContentType.Application.Json,
                    status = HttpStatusCode.BadRequest,
                )
            }
        }
    }

    // -------------------------------------------------------------------------
    // 4. Unified 100% Mandatory L1 AEAD Guard + Response Sealing Helper
    // -------------------------------------------------------------------------

    suspend fun handleL1EncryptedRequest(
        call: ApplicationCall,
        isNewPush: Boolean,
        block: suspend (
            peerDeviceId: String,
            member: GroupMemberRecord,
            plaintext: ByteArray,
            chunkIndex: Int,
        ) -> L1PlaintextResponse,
    ) {
        val headers = call.request.headers
        val sessionIdB64 = headers[L1HttpHeaders.SESSION_ID]
        val channelGen = headers[L1HttpHeaders.CHANNEL_GEN]?.toLongOrNull()
        val reqSeq = headers[L1HttpHeaders.REQ_SEQ]?.toLongOrNull()
        val reqSaltB64 = headers[L1HttpHeaders.REQ_SALT]
        val reqMacB64 = headers[L1HttpHeaders.REQ_MAC]
        val reqHeaderSha256B64 = headers[L1HttpHeaders.HEADER_SHA256]
        val chunkIndex = headers[L1HttpHeaders.CHUNK_INDEX]?.toIntOrNull() ?: 0

        if (sessionIdB64.isNullOrBlank()) {
            respondUnencryptedL1Error(call, 401, "L1_SESSION_UNKNOWN", "Missing ${L1HttpHeaders.SESSION_ID}", json)
            return
        }
        if (channelGen == null ||
            reqSeq == null ||
            reqSaltB64.isNullOrBlank() ||
            reqMacB64.isNullOrBlank() ||
            reqHeaderSha256B64.isNullOrBlank()
        ) {
            respondUnencryptedL1Error(call, 401, "L1_AUTH_FAILED", "Missing required L1 AEAD headers", json)
            return
        }

        val session =
            when (val lookup = sessionRegistry.lookupForRequest(sessionIdB64)) {
                is L1SessionLookup.Active -> lookup.entry
                is L1SessionLookup.RekeyRequired -> {
                    respondUnencryptedL1Error(call, 401, "L1_REKEY_REQUIRED", "L1 session requires rekey", json)
                    return
                }
                L1SessionLookup.Unknown -> {
                    respondUnencryptedL1Error(call, 401, "L1_SESSION_UNKNOWN", "Unknown L1 session", json)
                    return
                }
            }

        // Enforce peer is still ACTIVE in roster (immediately rejects revoked peers!).
        val activeMember =
            syncGroupService
                .getActiveMembers()
                .firstOrNull { it.deviceId == session.peerDeviceId && it.state == GroupMemberRecord.STATE_ACTIVE }
        if (activeMember == null) {
            sessionRegistry.evictPeer(session.peerDeviceId)
            respondUnencryptedL1Error(call, 401, "L1_SESSION_UNKNOWN", "Peer is no longer an active member", json)
            return
        }

        // Enforce single-owner channelGeneration lease + DRAINING read-only window.
        val genCheck = channelArbiter?.validateIncomingGeneration(session.peerDeviceId, channelGen, isNewPush)
        if (genCheck != null && !genCheck.accepted) {
            respondUnencryptedL1Error(
                call,
                genCheck.httpStatus,
                genCheck.errorCode ?: PeerChannelArbiterService.STALE_CHANNEL_GEN_CODE,
                "Stale channelGeneration=$channelGen",
                json,
            )
            return
        }

        val method =
            call.request.httpMethod.value
                .uppercase()
        val path = call.request.path()
        val query = call.request.queryString()
        val framedBodyB64: String =
            if (method == "GET" || method == "HEAD") {
                headers[L1HttpHeaders.GET_FRAMED_BODY_B64]
                    ?: codecs.base64Encode(runCatching { call.receive<ByteArray>() }.getOrDefault(ByteArray(0)))
            } else {
                codecs.base64Encode(call.receive<ByteArray>())
            }

        val opened =
            crypto.l1HttpOpenRequest(
                buildJsonObject {
                    put("sessionHandle", session.handle)
                    put("method", method)
                    put("path", path)
                    put("query", query)
                    put("headerSha256B64", reqHeaderSha256B64)
                    put("chunkIndex", chunkIndex)
                    put("channelGeneration", channelGen)
                    put("reqSeq", reqSeq)
                    put("reqSaltB64", reqSaltB64)
                    put("reqMacB64", reqMacB64)
                    put("blocksB64", buildJsonArray { add(framedBodyB64) })
                }.toString(),
            )
        if (opened.isFailure) {
            val errMsg = opened.exceptionOrNull()?.message.orEmpty()
            val (status, code) =
                when {
                    "L1_STALE_CHANNEL_GEN" in errMsg -> 409 to "L1_STALE_CHANNEL_GEN"
                    "L1_REPLAY_DUPLICATE" in errMsg -> 401 to "L1_REPLAY_DUPLICATE"
                    "L1_REPLAY_EXPIRED" in errMsg -> 401 to "L1_REPLAY_EXPIRED"
                    "L1_REKEY_REQUIRED" in errMsg -> 401 to "L1_REKEY_REQUIRED"
                    else -> 401 to "L1_AUTH_FAILED"
                }
            respondUnencryptedL1Error(call, status, code, errMsg.ifBlank { code }, json)
            return
        }

        sessionRegistry.recordFrameUse(sessionIdB64)
        val plaintext = codecs.base64Decode(opened.getOrThrow()["plaintextB64"]!!.jsonPrimitive.content)

        val plainResp =
            runCatching {
                block(session.peerDeviceId, activeMember, plaintext, chunkIndex)
            }.getOrElse { err ->
                logger.error(err) { "Unhandled error inside L1 route $method $path from ${session.peerDeviceId}" }
                L1PlaintextResponse(
                    httpStatus = 500,
                    bodyBytes =
                        json
                            .encodeToString(L1ErrorJson(errorCode = "INTERNAL_ERROR", message = err.message ?: "Error"))
                            .encodeToByteArray(),
                )
            }

        val respHeaderSha256B64 =
            L1HttpCryptoHelper.computeResponseHeaderSha256B64(crypto, plainResp.contentType, chunkIndex)
        val sealedResp =
            crypto
                .l1HttpSealResponse(
                    buildJsonObject {
                        put("sessionHandle", session.handle)
                        put("httpStatus", plainResp.httpStatus)
                        put("method", method)
                        put("path", path)
                        put("reqSeq", reqSeq)
                        put("reqSaltB64", reqSaltB64)
                        put("respHeaderSha256B64", respHeaderSha256B64)
                        put("chunkIndex", chunkIndex)
                        put("plaintextB64", codecs.base64Encode(plainResp.bodyBytes))
                    }.toString(),
                ).getOrThrow()

        val respFramedBytes =
            codecs.base64Decode(
                sealedResp["blocksB64"]!!
                    .jsonArray
                    .first()
                    .jsonPrimitive.content,
            )
        call.response.headers.append(L1HttpHeaders.SESSION_ID, sealedResp["sessionIdB64"]!!.jsonPrimitive.content)
        call.response.headers.append(
            L1HttpHeaders.CHANNEL_GEN,
            sealedResp["channelGeneration"]!!.jsonPrimitive.long.toString(),
        )
        call.response.headers.append(L1HttpHeaders.REQ_SEQ, sealedResp["reqSeq"]!!.jsonPrimitive.long.toString())
        call.response.headers.append(L1HttpHeaders.REQ_SALT, sealedResp["reqSaltB64"]!!.jsonPrimitive.content)
        call.response.headers.append(L1HttpHeaders.RESP_MAC, sealedResp["respMacB64"]!!.jsonPrimitive.content)
        call.response.headers.append(L1HttpHeaders.HEADER_SHA256, respHeaderSha256B64)
        call.response.headers.append(L1HttpHeaders.CHUNK_INDEX, chunkIndex.toString())

        call.respondBytes(
            bytes = respFramedBytes,
            contentType = ContentType.Application.OctetStream,
            status = HttpStatusCode.fromValue(plainResp.httpStatus),
        )
    }

    // -------------------------------------------------------------------------
    // 5. Mandatory L1 AEAD Routes
    // -------------------------------------------------------------------------

    post("/sync/v4/paste") {
        handleL1EncryptedRequest(call, isNewPush = true) { peerDeviceId, member, plaintext, _ ->
            if (!member.allowReceive) {
                return@handleL1EncryptedRequest L1PlaintextResponse(
                    httpStatus = 403,
                    bodyBytes =
                        json
                            .encodeToString(
                                V4PasteAckResponse(
                                    status = "REJECTED",
                                    errorCode = "SYNC_NOT_ALLOW_RECEIVE",
                                    message = "Receiving from peer $peerDeviceId is disabled",
                                ),
                            ).encodeToByteArray(),
                )
            }
            val envelope =
                runCatching { json.decodeFromString<SyncEventEnvelope>(plaintext.decodeToString()) }.getOrNull()
                    ?: return@handleL1EncryptedRequest L1PlaintextResponse(
                        httpStatus = 400,
                        bodyBytes =
                            json
                                .encodeToString(
                                    V4PasteAckResponse(
                                        status = "REJECTED",
                                        errorCode = "INVALID_ENVELOPE",
                                        message = "Malformed SyncEventEnvelope JSON",
                                    ),
                                ).encodeToByteArray(),
                    )

            val activeGroup = syncGroupService.getActiveGroup()
            if (envelope.groupId != activeGroup.groupId) {
                return@handleL1EncryptedRequest L1PlaintextResponse(
                    httpStatus = 403,
                    bodyBytes =
                        json
                            .encodeToString(
                                V4PasteAckResponse(
                                    status = "REJECTED",
                                    eventId = envelope.eventId,
                                    errorCode = "GROUP_ID_MISMATCH",
                                    message = "Envelope groupId does not match local SyncGroup",
                                ),
                            ).encodeToByteArray(),
                )
            }

            // Validate hopPath loop prevention via Rust before accepting.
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
                return@handleL1EncryptedRequest L1PlaintextResponse(
                    httpStatus = 200,
                    bodyBytes =
                        json
                            .encodeToString(
                                V4PasteAckResponse(
                                    status = "DUPLICATE_ACK",
                                    eventId = envelope.eventId,
                                    message = "Suppressed hopPath loop",
                                ),
                            ).encodeToByteArray(),
                )
            }

            // Mount SyncEventDedupGate BEFORE invoking onReceivePasteEnvelope!
            when (dedupGate.tryAcquireIncoming(envelope)) {
                DedupDecision.DUPLICATE_ACK ->
                    L1PlaintextResponse(
                        httpStatus = 200,
                        bodyBytes =
                            json
                                .encodeToString(
                                    V4PasteAckResponse(
                                        status = "DUPLICATE_ACK",
                                        eventId = envelope.eventId,
                                    ),
                                ).encodeToByteArray(),
                    )

                DedupDecision.EXPIRED_REPLAY ->
                    L1PlaintextResponse(
                        httpStatus = 409,
                        bodyBytes =
                            json
                                .encodeToString(
                                    V4PasteAckResponse(
                                        status = "EXPIRED_REPLAY",
                                        eventId = envelope.eventId,
                                        errorCode = "EXPIRED_REPLAY",
                                        message = "Envelope originSeq fell behind permanent 256-bit watermark",
                                    ),
                                ).encodeToByteArray(),
                    )

                DedupDecision.INVALID_SEQ ->
                    L1PlaintextResponse(
                        httpStatus = 400,
                        bodyBytes =
                            json
                                .encodeToString(
                                    V4PasteAckResponse(
                                        status = "INVALID_SEQ",
                                        eventId = envelope.eventId,
                                        errorCode = "INVALID_SEQ",
                                        message = "originSeq must be >= 1",
                                    ),
                                ).encodeToByteArray(),
                    )

                DedupDecision.ACCEPTED -> {
                    val outcomeResult = runCatching { onReceivePasteEnvelope(peerDeviceId, envelope) }
                    if (outcomeResult.isFailure) {
                        dedupGate.releaseInFlight(envelope)
                        val err = outcomeResult.exceptionOrNull()
                        logger.error(err) {
                            "Failed processing SyncEventEnvelope ${envelope.eventId} from $peerDeviceId"
                        }
                        L1PlaintextResponse(
                            httpStatus = 500,
                            bodyBytes =
                                json
                                    .encodeToString(
                                        V4PasteAckResponse(
                                            status = "ERROR",
                                            eventId = envelope.eventId,
                                            errorCode = "PASTE_RECEIVE_FAILED",
                                            message = err?.message ?: "Failed to process paste envelope",
                                        ),
                                    ).encodeToByteArray(),
                        )
                    } else {
                        val outcome = outcomeResult.getOrThrow()
                        when (
                            dedupGate.commitProcessed(
                                envelope = envelope,
                                pasteDataId = outcome.pasteDataId,
                                transferState = outcome.transferState,
                                manifestJson = outcome.manifestJson,
                            )
                        ) {
                            DedupDecision.ACCEPTED -> {
                                runCatching { onEnvelopeAcceptedForRelay?.invoke(peerDeviceId, envelope) }
                                    .onFailure { err ->
                                        if (err is CancellationException) throw err
                                        logger.warn(err) {
                                            "Failed relaying SyncEventEnvelope ${envelope.eventId}"
                                        }
                                    }
                                L1PlaintextResponse(
                                    httpStatus = 200,
                                    bodyBytes =
                                        json
                                            .encodeToString(
                                                V4PasteAckResponse(
                                                    status = "ACCEPTED",
                                                    eventId = envelope.eventId,
                                                ),
                                            ).encodeToByteArray(),
                                )
                            }

                            DedupDecision.DUPLICATE_ACK ->
                                L1PlaintextResponse(
                                    httpStatus = 200,
                                    bodyBytes =
                                        json
                                            .encodeToString(
                                                V4PasteAckResponse(
                                                    status = "DUPLICATE_ACK",
                                                    eventId = envelope.eventId,
                                                ),
                                            ).encodeToByteArray(),
                                )

                            DedupDecision.EXPIRED_REPLAY ->
                                L1PlaintextResponse(
                                    httpStatus = 409,
                                    bodyBytes =
                                        json
                                            .encodeToString(
                                                V4PasteAckResponse(
                                                    status = "EXPIRED_REPLAY",
                                                    eventId = envelope.eventId,
                                                    errorCode = "EXPIRED_REPLAY",
                                                    message =
                                                        "Envelope originSeq fell behind permanent 256-bit watermark",
                                                ),
                                            ).encodeToByteArray(),
                                )

                            DedupDecision.INVALID_SEQ ->
                                L1PlaintextResponse(
                                    httpStatus = 400,
                                    bodyBytes =
                                        json
                                            .encodeToString(
                                                V4PasteAckResponse(
                                                    status = "INVALID_SEQ",
                                                    eventId = envelope.eventId,
                                                    errorCode = "INVALID_SEQ",
                                                    message = "originSeq must be >= 1",
                                                ),
                                            ).encodeToByteArray(),
                                )
                        }
                    }
                }
            }
        }
    }

    get("/sync/v4/pull/pasteBatch") {
        handleL1EncryptedRequest(call, isNewPush = false) { peerDeviceId, member, _, _ ->
            if (!member.allowSend) {
                return@handleL1EncryptedRequest L1PlaintextResponse(
                    httpStatus = 403,
                    bodyBytes =
                        json
                            .encodeToString(
                                L1ErrorJson(errorCode = "SYNC_NOT_ALLOW_SEND", message = "Sending disabled"),
                            ).encodeToByteArray(),
                )
            }
            val createTime = call.request.queryParameters["createTime"]?.toLongOrNull()
            val limit = (call.request.queryParameters["limit"]?.toLongOrNull() ?: 10L).coerceIn(1L, 50L)
            val batchBytes = onPullPasteBatch(peerDeviceId, createTime, limit)
            L1PlaintextResponse(httpStatus = 200, bodyBytes = batchBytes, contentType = "application/json")
        }
    }

    post("/sync/v4/pull/file") {
        handleL1EncryptedRequest(call, isNewPush = false) { peerDeviceId, member, plaintext, chunkIndex ->
            if (!member.allowSend) {
                return@handleL1EncryptedRequest L1PlaintextResponse(
                    httpStatus = 403,
                    bodyBytes =
                        json
                            .encodeToString(
                                L1ErrorJson(errorCode = "SYNC_NOT_ALLOW_SEND", message = "Sending disabled"),
                            ).encodeToByteArray(),
                )
            }
            val chunkBytes = onPullFile(peerDeviceId, plaintext.decodeToString(), chunkIndex)
            if (chunkBytes == null) {
                L1PlaintextResponse(
                    httpStatus = 404,
                    bodyBytes =
                        json
                            .encodeToString(
                                L1ErrorJson(errorCode = "NOT_FOUND_CHUNK", message = "File chunk not found"),
                            ).encodeToByteArray(),
                )
            } else {
                L1PlaintextResponse(
                    httpStatus = 200,
                    bodyBytes = chunkBytes,
                    contentType = "application/octet-stream",
                )
            }
        }
    }

    get("/sync/v4/pull/icon/{source}") {
        handleL1EncryptedRequest(call, isNewPush = false) { peerDeviceId, member, _, _ ->
            if (!member.allowSend) {
                return@handleL1EncryptedRequest L1PlaintextResponse(
                    httpStatus = 403,
                    bodyBytes =
                        json
                            .encodeToString(
                                L1ErrorJson(errorCode = "SYNC_NOT_ALLOW_SEND", message = "Sending disabled"),
                            ).encodeToByteArray(),
                )
            }
            val source = call.parameters["source"].orEmpty()
            val originDeviceId =
                call.request.queryParameters["originDeviceId"]
                    ?.trim()
                    ?.takeIf { it.isNotBlank() }
            val iconBytes =
                if (source.isNotBlank()) onPullIcon(peerDeviceId, source, originDeviceId) else null
            if (iconBytes == null) {
                L1PlaintextResponse(
                    httpStatus = 404,
                    bodyBytes =
                        json
                            .encodeToString(L1ErrorJson(errorCode = "NOT_FOUND_ICON", message = "Icon not found"))
                            .encodeToByteArray(),
                )
            } else {
                L1PlaintextResponse(
                    httpStatus = 200,
                    bodyBytes = iconBytes,
                    contentType = "application/octet-stream",
                )
            }
        }
    }

    post("/sync/v4/roster/sync") {
        handleL1EncryptedRequest(call, isNewPush = false) { peerDeviceId, _, plaintext, _ ->
            val req =
                runCatching { json.decodeFromString<RosterSyncRequest>(plaintext.decodeToString()) }.getOrNull()
                    ?: return@handleL1EncryptedRequest L1PlaintextResponse(
                        httpStatus = 400,
                        bodyBytes =
                            json
                                .encodeToString(
                                    RosterSyncResponse(
                                        ok = false,
                                        groupId = "",
                                        errorCode = "INVALID_ROSTER_SYNC_REQUEST",
                                        message = "Malformed RosterSyncRequest JSON",
                                    ),
                                ).encodeToByteArray(),
                    )
            val resp =
                if (onRosterSync != null) {
                    onRosterSync(peerDeviceId, req)
                } else {
                    handleDefaultRosterSync(syncGroupService, req, json)
                }
            L1PlaintextResponse(
                httpStatus = if (resp.ok) 200 else 400,
                bodyBytes = json.encodeToString(resp).encodeToByteArray(),
            )
        }
    }

    post("/sync/v4/group/merge") {
        handleL1EncryptedRequest(call, isNewPush = false) { peerDeviceId, member, plaintext, _ ->
            if (member.role != GroupMemberRecord.ROLE_ADMIN) {
                return@handleL1EncryptedRequest L1PlaintextResponse(
                    httpStatus = 403,
                    bodyBytes =
                        json
                            .encodeToString(
                                GroupMergeHttpResponse(
                                    ok = false,
                                    errorCode = "ADMIN_ROLE_REQUIRED",
                                    message = "GROUP_MERGE requires ADMIN role",
                                ),
                            ).encodeToByteArray(),
                )
            }
            val req =
                runCatching { json.decodeFromString<GroupMergeHttpRequest>(plaintext.decodeToString()) }.getOrNull()
                    ?: return@handleL1EncryptedRequest L1PlaintextResponse(
                        httpStatus = 400,
                        bodyBytes =
                            json
                                .encodeToString(
                                    GroupMergeHttpResponse(
                                        ok = false,
                                        errorCode = "INVALID_MERGE_REQUEST",
                                        message = "Malformed GroupMergeHttpRequest JSON",
                                    ),
                                ).encodeToByteArray(),
                    )
            val resp =
                if (onGroupMerge != null) {
                    onGroupMerge(peerDeviceId, req)
                } else {
                    syncGroupService
                        .executeGroupMerge(
                            remoteGroupId = req.remoteGroupId,
                            remoteEventsJson = req.remoteEventsJson,
                            remoteCoSignerDeviceId = req.remoteCoSignerDeviceId,
                            remoteCoSignerSignPubB64 = req.remoteCoSignerSignPubB64,
                            remoteCoSignatureB64 = req.remoteCoSignatureB64,
                            winnerGroupId = req.winnerGroupId,
                        ).fold(
                            onSuccess = { merged ->
                                GroupMergeHttpResponse(
                                    ok = true,
                                    groupId = merged.groupId,
                                    activeKeyEpoch = merged.activeKeyEpoch,
                                )
                            },
                            onFailure = { err ->
                                GroupMergeHttpResponse(
                                    ok = false,
                                    errorCode = "GROUP_MERGE_FAILED",
                                    message = err.message ?: "Group merge failed",
                                )
                            },
                        )
                }
            L1PlaintextResponse(
                httpStatus = if (resp.ok) 200 else 400,
                bodyBytes = json.encodeToString(resp).encodeToByteArray(),
            )
        }
    }
}

private suspend fun respondUnencryptedL1Error(
    call: ApplicationCall,
    httpStatus: Int,
    errorCode: String,
    message: String,
    json: Json,
) {
    call.response.headers.append(L1HttpHeaders.ERROR_CODE, errorCode)
    call.respondText(
        text = json.encodeToString(L1ErrorJson(errorCode = errorCode, message = message)),
        contentType = ContentType.Application.Json,
        status = HttpStatusCode.fromValue(httpStatus),
    )
}

private suspend fun handleDefaultRosterSync(
    syncGroupService: SyncGroupService,
    req: RosterSyncRequest,
    json: Json,
): RosterSyncResponse {
    val active = syncGroupService.getActiveGroup()
    if (req.groupId != active.groupId) {
        return RosterSyncResponse(
            ok = false,
            groupId = active.groupId,
            errorCode = "GROUP_ID_MISMATCH",
            message = "Expected groupId=${active.groupId}, got ${req.groupId}",
        )
    }
    val localHeads =
        runCatching { json.decodeFromString<List<String>>(active.headHashesJson) }.getOrDefault(emptyList())

    return when (req.action.uppercase()) {
        PeerGossipRosterTransport.ACTION_DIGEST -> {
            val allEvents =
                if (req.headHashes.distinct().sorted() != localHeads.distinct().sorted()) {
                    syncGroupService.getAllRosterEventsJson()
                } else {
                    emptyList()
                }
            RosterSyncResponse(
                ok = true,
                groupId = active.groupId,
                headHashes = localHeads,
                eventsJson = allEvents,
                compileStatus = active.compileStatus,
            )
        }

        PeerGossipRosterTransport.ACTION_PUSH_EVENTS -> {
            syncGroupService
                .ingestRemoteRosterEvents(req.eventsJson, req.loserProofsByHash)
                .fold(
                    onSuccess = { updated ->
                        val updatedHeads =
                            runCatching { json.decodeFromString<List<String>>(updated.headHashesJson) }
                                .getOrDefault(emptyList())
                        RosterSyncResponse(
                            ok = true,
                            groupId = updated.groupId,
                            headHashes = updatedHeads,
                            compileStatus = updated.compileStatus,
                        )
                    },
                    onFailure = { err ->
                        RosterSyncResponse(
                            ok = false,
                            groupId = active.groupId,
                            headHashes = localHeads,
                            errorCode = "ROSTER_INGEST_FAILED",
                            message = err.message ?: "Failed to ingest remote roster events",
                        )
                    },
                )
        }

        PeerGossipRosterTransport.ACTION_PULL_MISSING -> {
            val known = req.knownEventIds.toSet()
            val missing =
                syncGroupService.getAllRosterEventsJson().filter { raw ->
                    val id =
                        runCatching {
                            json
                                .parseToJsonElement(raw)
                                .jsonObject["eventId"]
                                ?.jsonPrimitive
                                ?.content
                        }.getOrNull()
                    id == null || id !in known
                }
            RosterSyncResponse(
                ok = true,
                groupId = active.groupId,
                headHashes = localHeads,
                eventsJson = missing,
                compileStatus = active.compileStatus,
            )
        }

        else ->
            RosterSyncResponse(
                ok = false,
                groupId = active.groupId,
                errorCode = "UNKNOWN_ROSTER_ACTION",
                message = "Unsupported roster sync action=${req.action}",
            )
    }
}

private const val MAX_CONTROL_PLANE_BODY_BYTES = 4 * 1024 * 1024

private sealed interface BoundedRequestBody {
    data class Ok(
        val text: String,
    ) : BoundedRequestBody

    data object TooLarge : BoundedRequestBody

    data object ReadError : BoundedRequestBody
}

private suspend fun readBoundedRequestText(
    call: ApplicationCall,
    maxBytes: Int = MAX_CONTROL_PLANE_BODY_BYTES,
): BoundedRequestBody {
    val declaredLength = call.request.headers[HttpHeaders.ContentLength]?.toLongOrNull()
    if (declaredLength != null && declaredLength > maxBytes.toLong()) {
        return BoundedRequestBody.TooLarge
    }
    return try {
        val channel = call.receiveChannel()
        val chunks = ArrayList<ByteArray>()
        val scratch = ByteArray(16 * 1024)
        var totalRead = 0
        try {
            while (true) {
                val read = channel.readAvailable(scratch, 0, scratch.size)
                if (read < 0) break
                if (read == 0) continue
                totalRead += read
                if (totalRead > maxBytes) {
                    return BoundedRequestBody.TooLarge
                }
                chunks.add(scratch.copyOf(read))
            }
        } finally {
            runCatching { channel.cancel(null) }
        }
        val out = ByteArray(totalRead)
        var offset = 0
        for (chunk in chunks) {
            chunk.copyInto(out, offset)
            offset += chunk.size
        }
        BoundedRequestBody.Ok(out.decodeToString())
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        BoundedRequestBody.ReadError
    }
}
