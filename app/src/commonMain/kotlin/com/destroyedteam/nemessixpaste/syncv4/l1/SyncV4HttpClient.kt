package com.destroyedteam.nemessixpaste.syncv4.l1

import com.destroyedteam.nemessixpaste.db.syncgroup.GroupMemberRecord
import com.destroyedteam.nemessixpaste.syncv4.contracts.ChannelProbeMeasurement
import com.destroyedteam.nemessixpaste.syncv4.contracts.ChannelSendAck
import com.destroyedteam.nemessixpaste.syncv4.contracts.ChannelTransport
import com.destroyedteam.nemessixpaste.syncv4.contracts.RosterSyncTransport
import com.destroyedteam.nemessixpaste.syncv4.crypto.SyncV4CryptoGateway
import com.destroyedteam.nemessixpaste.syncv4.group.PeerGossipRosterTransport
import com.destroyedteam.nemessixpaste.syncv4.group.SyncGroupService
import com.destroyedteam.nemessixpaste.utils.DateUtils
import com.destroyedteam.nemessixpaste.utils.getCodecsUtils
import dev.whyoleg.cryptography.random.CryptographyRandom
import io.github.oshai.kotlinlogging.KotlinLogging
import io.ktor.client.*
import io.ktor.client.engine.cio.*
import io.ktor.client.plugins.*
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import io.ktor.http.content.*
import io.ktor.utils.io.readAvailable
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import kotlin.time.TimeSource

object L1HttpHeaders {
    const val SESSION_ID = "X-NP-Session-Id"
    const val CHANNEL_GEN = "X-NP-Channel-Gen"
    const val REQ_SEQ = "X-NP-Req-Seq"
    const val REQ_SALT = "X-NP-Req-Salt"
    const val REQ_MAC = "X-NP-Req-Mac"
    const val HEADER_SHA256 = "X-NP-Header-Sha256"
    const val CHUNK_INDEX = "X-NP-Chunk-Index"
    const val RESP_MAC = "X-NP-Resp-Mac"
    const val ERROR_CODE = "X-NP-Error-Code"
    const val GET_FRAMED_BODY_B64 = "X-NP-Body-B64"
}

@Serializable
data class L1HandshakeRequest(
    val step: Int,
    val channelGeneration: Long? = null,
    val msg1B64: String? = null,
    val handshakeId: String? = null,
    val msg3B64: String? = null,
)

@Serializable
data class L1HandshakeResponse(
    val ok: Boolean,
    val handshakeId: String? = null,
    val msg2B64: String? = null,
    val sessionIdB64: String? = null,
    val channelGeneration: Long? = null,
    val errorCode: String? = null,
    val message: String? = null,
)

@Serializable
data class V4ProbeRequest(
    val probeNonceB64: String,
)

@Serializable
data class V4ProbeResponse(
    val deviceId: String,
    val groupTag: String,
    val probeNonceB64: String,
    val signatureB64: String,
)

@Serializable
data class V4PasteAckResponse(
    val status: String,
    val eventId: String? = null,
    val errorCode: String? = null,
    val message: String? = null,
)

data class L1HttpResponse(
    val statusCode: Int,
    val bodyBytes: ByteArray,
    val contentType: String = "application/json",
) {
    fun bodyAsText(): String = bodyBytes.decodeToString()
}

class L1HttpTransportException(
    val statusCode: Int,
    val errorCode: String,
    override val message: String,
) : Exception(message)

object L1HttpCryptoHelper {
    private val codecs = getCodecsUtils()

    fun computeRequestHeaderSha256B64(
        crypto: SyncV4CryptoGateway,
        contentType: String,
        chunkIndex: Int,
    ): String {
        val hex = crypto.sha256Bytes("np-v4-req-hdr|$contentType|$chunkIndex".encodeToByteArray()).getOrThrow()
        return codecs.base64Encode(hexToBytes(hex))
    }

    fun computeResponseHeaderSha256B64(
        crypto: SyncV4CryptoGateway,
        contentType: String,
        chunkIndex: Int,
    ): String {
        val hex = crypto.sha256Bytes("np-v4-resp-hdr|$contentType|$chunkIndex".encodeToByteArray()).getOrThrow()
        return codecs.base64Encode(hexToBytes(hex))
    }

    fun computeGroupTag(
        crypto: SyncV4CryptoGateway,
        groupId: String,
    ): String = crypto.sha256Bytes("np-v4-group-tag|$groupId".encodeToByteArray()).getOrThrow().take(16)

    fun probeSignatureMessageB64(
        deviceId: String,
        groupTag: String,
        probeNonceB64: String,
    ): String = codecs.base64Encode("np-v4-probe-v1|$deviceId|$groupTag|$probeNonceB64".encodeToByteArray())

    fun buildPeersJsonArray(members: List<GroupMemberRecord>): JsonArray =
        buildJsonArray {
            members
                .filter {
                    it.state == GroupMemberRecord.STATE_ACTIVE &&
                        it.signPublicKey.size == 32 &&
                        it.kxPublicKey.size == 32
                }.forEach { m ->
                    add(
                        buildJsonObject {
                            put("deviceId", m.deviceId)
                            put("signPubB64", codecs.base64Encode(m.signPublicKey))
                            put("kxPubB64", codecs.base64Encode(m.kxPublicKey))
                        },
                    )
                }
        }

    fun hexToBytes(hex: String): ByteArray {
        require(hex.length % 2 == 0) { "Hex string must have even length" }
        return ByteArray(hex.length / 2) { i ->
            hex.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
    }

    fun bytesToHex(bytes: ByteArray): String =
        bytes.joinToString("") { b -> (b.toInt() and 0xFF).toString(16).padStart(2, '0') }

    fun normalizeHttpUrl(
        endpoint: String,
        path: String,
        query: String = "",
    ): String {
        val trimmed = endpoint.trim().removeSuffix("/")
        val base =
            if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
                trimmed
            } else {
                "http://$trimmed"
            }
        val normalizedPath = if (path.startsWith("/")) path else "/$path"
        return if (query.isNotBlank()) "$base$normalizedPath?$query" else "$base$normalizedPath"
    }
}

/**
 * Mandatory L1 Noise_XX AEAD HTTP client for `/sync/v4/...` (RFC-004 v2.1 §2.5.1, §3.1, §5.3).
 *
 * Implements [ChannelTransport] for Tier 1A/1B/2 direct transports and exposes helpers for
 * [PeerGossipRosterTransport], `/sync/v4/probe`, `/sync/v4/pull/...`, and `/sync/v4/group/merge`.
 */
class SyncV4HttpClient(
    private val crypto: SyncV4CryptoGateway,
    private val syncGroupService: SyncGroupService,
    private val sessionRegistry: L1SessionRegistry,
    httpClient: HttpClient? = null,
    private val nowMs: () -> Long = { DateUtils.nowEpochMilliseconds() },
) : ChannelTransport {
    private val logger = KotlinLogging.logger {}
    private val codecs = getCodecsUtils()
    private val json =
        Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }
    private val ownsHttpClient = httpClient == null
    private val client: HttpClient =
        httpClient ?: HttpClient(CIO) {
            install(DefaultRequest) {
                header(HttpHeaders.AcceptEncoding, "identity")
            }
            install(HttpTimeout) {
                connectTimeoutMillis = 1_500L
                socketTimeoutMillis = 15_000L
                requestTimeoutMillis = 15_000L
            }
        }

    override val transportId: String = "direct-noise-http-ws"

    override val supportedTiers: Set<Int> = setOf(1, 2)

    /**
     * Executes the 1.5-RTT `Noise_XX` handshake over `POST /sync/v4/session/handshake`
     * (step 1 `msg1 -> msg2`, step 2 `msg3 -> ok`) and registers the resulting `L1Session` handle.
     */
    suspend fun performHandshake(
        endpoint: String,
        channelGeneration: Long,
        timeoutMs: Long = 5_000L,
    ): Result<L1SessionEntry> =
        runCatching {
            val group = syncGroupService.getActiveGroup()
            val identity = syncGroupService.getLocalIdentity()
            val activeMembers = syncGroupService.getActiveMembers()
            val headHashes =
                runCatching { json.decodeFromString<List<String>>(group.headHashesJson) }.getOrDefault(emptyList())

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
            val initiatorHandle = startResp["handle"]!!.jsonPrimitive.long
            val msg1B64 = startResp["msg1B64"]!!.jsonPrimitive.content
            var initiatorConsumed = false
            var sessionHandleToCleanup: Long? = null

            try {
                val url = L1HttpCryptoHelper.normalizeHttpUrl(endpoint, "/sync/v4/session/handshake")
                val step1Req =
                    L1HandshakeRequest(
                        step = 1,
                        channelGeneration = channelGeneration,
                        msg1B64 = msg1B64,
                    )
                val step1Http =
                    client.post(url) {
                        timeout {
                            connectTimeoutMillis = minOf(timeoutMs, 2_000L)
                            requestTimeoutMillis = timeoutMs
                            socketTimeoutMillis = timeoutMs
                        }
                        contentType(ContentType.Application.Json)
                        setBody(TextContent(json.encodeToString(step1Req), ContentType.Application.Json))
                    }
                if (!step1Http.status.isSuccess()) {
                    val rawErrBody = runCatching { readBoundedErrorBody(step1Http) }.getOrDefault("")
                    val errResp = runCatching { json.decodeFromString<L1HandshakeResponse>(rawErrBody) }.getOrNull()
                    val safeMsg =
                        errResp?.message?.let(::sanitizeUntrustedPeerErrorBody)
                            ?: "L1 handshake step 1 failed (${step1Http.status.value})"
                    throw L1HttpTransportException(
                        statusCode = step1Http.status.value,
                        errorCode = errResp?.errorCode ?: "L1_HANDSHAKE_STEP1_FAILED",
                        message = safeMsg,
                    )
                }
                val step1Body = step1Http.bodyAsText()
                val step1Parsed = json.decodeFromString<L1HandshakeResponse>(step1Body)
                val handshakeId = step1Parsed.handshakeId ?: error("Missing handshakeId in step 1 response")
                val msg2B64 = step1Parsed.msg2B64 ?: error("Missing msg2B64 in step 1 response")

                initiatorConsumed = true
                val step2Crypto =
                    crypto
                        .l1InitiatorStep2(
                            buildJsonObject {
                                put("handle", initiatorHandle)
                                put("msg2B64", msg2B64)
                                put("peers", L1HttpCryptoHelper.buildPeersJsonArray(activeMembers))
                            }.toString(),
                        ).getOrThrow()

                val sessionHandle = step2Crypto["sessionHandle"]!!.jsonPrimitive.long
                sessionHandleToCleanup = sessionHandle
                val sessionIdB64 = step2Crypto["sessionIdB64"]!!.jsonPrimitive.content
                val confirmedGen = step2Crypto["channelGeneration"]!!.jsonPrimitive.long
                val peerDeviceId = step2Crypto["peerDeviceId"]!!.jsonPrimitive.content
                val peerActiveKeyEpoch = step2Crypto["peerActiveKeyEpoch"]!!.jsonPrimitive.long
                val peerHeadHashes =
                    step2Crypto["peerHeadHashes"]?.jsonArray?.map { it.jsonPrimitive.content }.orEmpty()
                val msg3B64 = step2Crypto["msg3B64"]!!.jsonPrimitive.content

                val step2Req =
                    L1HandshakeRequest(
                        step = 2,
                        handshakeId = handshakeId,
                        msg3B64 = msg3B64,
                    )
                val step2Http =
                    client.post(url) {
                        timeout {
                            connectTimeoutMillis = minOf(timeoutMs, 2_000L)
                            requestTimeoutMillis = timeoutMs
                            socketTimeoutMillis = timeoutMs
                        }
                        contentType(ContentType.Application.Json)
                        setBody(TextContent(json.encodeToString(step2Req), ContentType.Application.Json))
                    }
                if (!step2Http.status.isSuccess()) {
                    val rawErrBody = runCatching { readBoundedErrorBody(step2Http) }.getOrDefault("")
                    val errResp = runCatching { json.decodeFromString<L1HandshakeResponse>(rawErrBody) }.getOrNull()
                    val errorCode = errResp?.errorCode ?: "L1_HANDSHAKE_STEP2_FAILED"
                    val safeMsg =
                        errResp?.message?.let(::sanitizeUntrustedPeerErrorBody)
                            ?: "L1 handshake step 2 failed (${step2Http.status.value})"
                    throw L1HttpTransportException(
                        statusCode = step2Http.status.value,
                        errorCode = errorCode,
                        message = safeMsg,
                    )
                }

                val now = nowMs()
                val entry =
                    L1SessionEntry(
                        handle = sessionHandle,
                        sessionIdB64 = sessionIdB64,
                        peerDeviceId = peerDeviceId,
                        channelGeneration = confirmedGen,
                        isInitiator = true,
                        createdAtMs = now,
                        lastUsedAtMs = now,
                        frameCount = 0L,
                        peerActiveKeyEpoch = peerActiveKeyEpoch,
                        peerHeadHashes = peerHeadHashes,
                    )
                sessionRegistry.register(entry)
                sessionHandleToCleanup = null
                entry
            } finally {
                if (!initiatorConsumed) {
                    crypto.handleClose(initiatorHandle)
                }
                sessionHandleToCleanup?.let { crypto.handleClose(it) }
            }
        }

    /**
     * Sends a mandatory L1 AEAD encrypted HTTP request to [endpoint], automatically performing
     * one re-handshake and retry with fresh `reqSeq`/`reqSalt` on `401 L1_SESSION_UNKNOWN` or
     * `401 L1_REKEY_REQUIRED`, and strictly verifying response echo headers, `X-NP-Resp-Mac`,
     * and unique final-block EOF framing.
     */
    suspend fun sendEncryptedRequest(
        peerDeviceId: String,
        endpoint: String,
        method: String,
        path: String,
        query: String = "",
        chunkIndex: Int = 0,
        bodyBytes: ByteArray = ByteArray(0),
        channelGeneration: Long = 1L,
        contentType: String = "application/json",
        timeoutMs: Long = 15_000L,
    ): Result<L1HttpResponse> =
        runCatching {
            val normalizedMethod = method.uppercase()
            var attempt = 0
            while (true) {
                attempt++
                val session =
                    sessionRegistry.getActiveForPeer(peerDeviceId, preferredChannelGen = channelGeneration)
                        ?: performHandshake(
                            endpoint = endpoint,
                            channelGeneration = channelGeneration,
                            timeoutMs = minOf(timeoutMs, 5_000L),
                        ).getOrThrow()

                val reqHeaderSha256B64 =
                    L1HttpCryptoHelper.computeRequestHeaderSha256B64(crypto, contentType, chunkIndex)
                val sealed =
                    crypto
                        .l1HttpSealRequest(
                            buildJsonObject {
                                put("sessionHandle", session.handle)
                                put("method", normalizedMethod)
                                put("path", path)
                                put("query", query)
                                put("headerSha256B64", reqHeaderSha256B64)
                                put("chunkIndex", chunkIndex)
                                put("plaintextB64", codecs.base64Encode(bodyBytes))
                            }.toString(),
                        ).getOrElse { err ->
                            val msg = err.message.orEmpty()
                            if (msg.contains("unknown sync handle", ignoreCase = true)) {
                                sessionRegistry.detachOrRemoveHttpSession(session.sessionIdB64)
                                sessionRegistry.removeSession(session.sessionIdB64)
                                if (attempt == 1) {
                                    logger.debug {
                                        "L1 session handle closed before seal for $peerDeviceId; re-handshaking"
                                    }
                                    continue
                                }
                            }
                            throw err
                        }

                val sentSessionIdB64 = sealed["sessionIdB64"]!!.jsonPrimitive.content
                val sentChannelGen = sealed["channelGeneration"]!!.jsonPrimitive.long
                val sentReqSeq = sealed["reqSeq"]!!.jsonPrimitive.long
                val sentReqSaltB64 = sealed["reqSaltB64"]!!.jsonPrimitive.content
                val reqMacB64 = sealed["reqMacB64"]!!.jsonPrimitive.content
                val framedB64 =
                    sealed["blocksB64"]!!
                        .jsonArray
                        .first()
                        .jsonPrimitive.content
                val framedBytes = codecs.base64Decode(framedB64)

                val url = L1HttpCryptoHelper.normalizeHttpUrl(endpoint, path, query)
                val response =
                    client.request(url) {
                        this.method = HttpMethod.parse(normalizedMethod)
                        timeout {
                            connectTimeoutMillis = minOf(timeoutMs, 2_000L)
                            requestTimeoutMillis = timeoutMs
                            socketTimeoutMillis = timeoutMs
                        }
                        header(L1HttpHeaders.SESSION_ID, sentSessionIdB64)
                        header(L1HttpHeaders.CHANNEL_GEN, sentChannelGen.toString())
                        header(L1HttpHeaders.REQ_SEQ, sentReqSeq.toString())
                        header(L1HttpHeaders.REQ_SALT, sentReqSaltB64)
                        header(L1HttpHeaders.REQ_MAC, reqMacB64)
                        header(L1HttpHeaders.HEADER_SHA256, reqHeaderSha256B64)
                        header(L1HttpHeaders.CHUNK_INDEX, chunkIndex.toString())
                        if (normalizedMethod == "GET" || normalizedMethod == "HEAD") {
                            header(L1HttpHeaders.GET_FRAMED_BODY_B64, framedB64)
                        } else {
                            setBody(ByteArrayContent(framedBytes, ContentType.Application.OctetStream))
                        }
                    }

                val respErrorCode = response.headers[L1HttpHeaders.ERROR_CODE]
                val respMacB64 = response.headers[L1HttpHeaders.RESP_MAC]

                // Automatic 1-retry re-handshake on 401 L1_SESSION_UNKNOWN / L1_REKEY_REQUIRED.
                if (response.status.value == 401 &&
                    respMacB64 == null &&
                    (respErrorCode == "L1_SESSION_UNKNOWN" || respErrorCode == "L1_REKEY_REQUIRED") &&
                    attempt == 1
                ) {
                    val retryErrText = runCatching { readBoundedErrorBody(response) }.getOrDefault("")
                    logger.debug {
                        "L1 session rejected ($respErrorCode) by $peerDeviceId; performing automatic re-handshake"
                    }
                    if ("Peer is no longer an active member" in retryErrText) {
                        sessionRegistry.evictPeer(peerDeviceId)
                    } else {
                        sessionRegistry.detachOrRemoveHttpSession(sentSessionIdB64)
                    }
                    continue
                }

                if (respMacB64 == null) {
                    val errCode = respErrorCode ?: "L1_UNAUTHENTICATED_RESPONSE"
                    val rawErrText = runCatching { readBoundedErrorBody(response) }.getOrDefault("")
                    val safeErrText = sanitizeUntrustedPeerErrorBody(rawErrText)
                    if (response.status.value == 401 &&
                        (
                            errCode == "L1_IDENTITY_MISMATCH" ||
                                "L1_IDENTITY_MISMATCH" in safeErrText ||
                                "Peer is no longer an active member" in safeErrText
                        )
                    ) {
                        sessionRegistry.evictPeer(peerDeviceId)
                    }
                    throw L1HttpTransportException(
                        statusCode = response.status.value,
                        errorCode = errCode,
                        message =
                            "L1 request $normalizedMethod $path rejected " +
                                "(${response.status.value} $errCode): $safeErrText",
                    )
                }

                val respSessionIdB64 =
                    response.headers[L1HttpHeaders.SESSION_ID]
                        ?: throw L1HttpTransportException(
                            response.status.value,
                            "L1_RESPONSE_BINDING_MISMATCH",
                            "Missing ${L1HttpHeaders.SESSION_ID} echo header",
                        )
                val respChannelGen =
                    response.headers[L1HttpHeaders.CHANNEL_GEN]?.toLongOrNull()
                        ?: throw L1HttpTransportException(
                            response.status.value,
                            "L1_RESPONSE_BINDING_MISMATCH",
                            "Missing ${L1HttpHeaders.CHANNEL_GEN} echo header",
                        )
                val respReqSeq =
                    response.headers[L1HttpHeaders.REQ_SEQ]?.toLongOrNull()
                        ?: throw L1HttpTransportException(
                            response.status.value,
                            "L1_RESPONSE_BINDING_MISMATCH",
                            "Missing ${L1HttpHeaders.REQ_SEQ} echo header",
                        )
                val respReqSaltB64 =
                    response.headers[L1HttpHeaders.REQ_SALT]
                        ?: throw L1HttpTransportException(
                            response.status.value,
                            "L1_RESPONSE_BINDING_MISMATCH",
                            "Missing ${L1HttpHeaders.REQ_SALT} echo header",
                        )
                val respHeaderSha256B64 =
                    response.headers[L1HttpHeaders.HEADER_SHA256]?.takeIf { it.isNotBlank() }
                        ?: throw L1HttpTransportException(
                            response.status.value,
                            "L1_RESPONSE_BINDING_MISMATCH",
                            "Missing ${L1HttpHeaders.HEADER_SHA256} header",
                        )
                val respFramedBody = readBoundedResponseBytes(response, MAX_L1_RESPONSE_BODY_BYTES)

                val opened =
                    crypto
                        .l1HttpOpenResponse(
                            buildJsonObject {
                                put("sessionHandle", session.handle)
                                put("httpStatus", response.status.value)
                                put("method", normalizedMethod)
                                put("path", path)
                                put("reqSeq", sentReqSeq)
                                put("reqSaltB64", sentReqSaltB64)
                                put("respHeaderSha256B64", respHeaderSha256B64)
                                put("chunkIndex", chunkIndex)
                                put("sentSessionIdB64", sentSessionIdB64)
                                put("sentChannelGen", sentChannelGen)
                                put("sentReqSeq", sentReqSeq)
                                put("sentReqSaltB64", sentReqSaltB64)
                                put("respSessionIdB64", respSessionIdB64)
                                put("respChannelGen", respChannelGen)
                                put("respReqSeq", respReqSeq)
                                put("respReqSaltB64", respReqSaltB64)
                                put("respMacB64", respMacB64)
                                put("blocksB64", buildJsonArray { add(codecs.base64Encode(respFramedBody)) })
                            }.toString(),
                        ).getOrElse { err ->
                            val msg = err.message.orEmpty()
                            if (msg.contains("unknown sync handle", ignoreCase = true)) {
                                sessionRegistry.detachOrRemoveHttpSession(sentSessionIdB64)
                                sessionRegistry.removeSession(sentSessionIdB64)
                                if (attempt == 1) {
                                    logger.debug {
                                        "L1 handle closed before open for $peerDeviceId; re-handshaking"
                                    }
                                    continue
                                }
                            }
                            val code =
                                when {
                                    "L1_TRUNCATED_RESPONSE" in msg -> "L1_TRUNCATED_RESPONSE"
                                    "L1_RESPONSE_BINDING_MISMATCH" in msg -> "L1_RESPONSE_BINDING_MISMATCH"
                                    else -> "L1_RESPONSE_VERIFY_FAILED"
                                }
                            throw L1HttpTransportException(response.status.value, code, msg)
                        }

                sessionRegistry.recordFrameUse(sentSessionIdB64)
                val plaintextBytes = codecs.base64Decode(opened["plaintextB64"]!!.jsonPrimitive.content)
                return@runCatching L1HttpResponse(
                    statusCode = response.status.value,
                    bodyBytes = plaintextBytes,
                    contentType = response.contentType()?.withoutParameters()?.toString() ?: "application/json",
                )
            }
            @Suppress("UNREACHABLE_CODE")
            error("L1 HTTP request exited unexpectedly")
        }

    /**
     * Stateless Ed25519 challenge-response probe (`POST /sync/v4/probe`) measuring real RTT and
     * verifying `{deviceId, groupTag, probeNonce}` against active roster member's `signPublicKey`.
     */
    override suspend fun probeEndpoint(
        peerDeviceId: String,
        endpoint: String,
        timeoutMs: Long,
    ): Result<ChannelProbeMeasurement> =
        runCatching {
            val activeMembers = syncGroupService.getActiveMembers()
            val peerMember =
                activeMembers.firstOrNull {
                    it.deviceId == peerDeviceId && it.state == GroupMemberRecord.STATE_ACTIVE
                } ?: error("Peer $peerDeviceId is not an ACTIVE roster member")
            val activeGroup = syncGroupService.getActiveGroup()
            val expectedGroupTag = L1HttpCryptoHelper.computeGroupTag(crypto, activeGroup.groupId)

            val nonceB64 = codecs.base64Encode(CryptographyRandom.nextBytes(16))
            val url = L1HttpCryptoHelper.normalizeHttpUrl(endpoint, "/sync/v4/probe")
            val start = TimeSource.Monotonic.markNow()
            val resp =
                client.post(url) {
                    timeout {
                        connectTimeoutMillis = minOf(timeoutMs, 1_500L)
                        requestTimeoutMillis = timeoutMs
                        socketTimeoutMillis = timeoutMs
                    }
                    contentType(ContentType.Application.Json)
                    setBody(
                        TextContent(
                            json.encodeToString(V4ProbeRequest(probeNonceB64 = nonceB64)),
                            ContentType.Application.Json,
                        ),
                    )
                }
            val rttMs = start.elapsedNow().inWholeMicroseconds / 1_000.0
            if (!resp.status.isSuccess()) {
                val rawErrBody = runCatching { readBoundedErrorBody(resp) }.getOrDefault("")
                val safeErrBody = sanitizeUntrustedPeerErrorBody(rawErrBody)
                val detail = if (safeErrBody.isNotEmpty()) ": $safeErrBody" else ""
                error("Probe to $endpoint failed with HTTP ${resp.status.value}$detail")
            }
            val parsed = json.decodeFromString<V4ProbeResponse>(resp.bodyAsText())
            if (parsed.deviceId != peerDeviceId || parsed.probeNonceB64 != nonceB64) {
                return@runCatching ChannelProbeMeasurement(
                    deviceId = parsed.deviceId,
                    endpoint = endpoint,
                    rttMs = rttMs,
                    groupTag = parsed.groupTag,
                    authenticated = false,
                )
            }
            val signPubB64 = codecs.base64Encode(peerMember.signPublicKey)
            val msgB64 =
                L1HttpCryptoHelper.probeSignatureMessageB64(
                    deviceId = parsed.deviceId,
                    groupTag = parsed.groupTag,
                    probeNonceB64 = parsed.probeNonceB64,
                )
            val sigValid = crypto.ed25519Verify(signPubB64, msgB64, parsed.signatureB64).getOrDefault(false)
            val groupMatch = parsed.groupTag == expectedGroupTag
            ChannelProbeMeasurement(
                deviceId = parsed.deviceId,
                endpoint = endpoint,
                rttMs = rttMs,
                groupTag = parsed.groupTag,
                authenticated = sigValid && groupMatch,
            )
        }

    override suspend fun sendEnvelope(
        peerDeviceId: String,
        endpoint: String,
        channelGeneration: Long,
        envelopeJson: String,
    ): Result<ChannelSendAck> =
        sendEncryptedRequest(
            peerDeviceId = peerDeviceId,
            endpoint = endpoint,
            method = "POST",
            path = "/sync/v4/paste",
            query = "",
            chunkIndex = 0,
            bodyBytes = envelopeJson.encodeToByteArray(),
            channelGeneration = channelGeneration,
        ).map { resp ->
            val ack = runCatching { json.decodeFromString<V4PasteAckResponse>(resp.bodyAsText()) }.getOrNull()
            when {
                resp.statusCode in 200..299 && ack?.status == "DUPLICATE_ACK" ->
                    ChannelSendAck(accepted = true, duplicate = true, statusCode = resp.statusCode)
                resp.statusCode in 200..299 ->
                    ChannelSendAck(accepted = true, duplicate = false, statusCode = resp.statusCode)
                else ->
                    ChannelSendAck(
                        accepted = false,
                        duplicate = false,
                        statusCode = resp.statusCode,
                        errorCode = ack?.errorCode ?: ack?.status ?: "HTTP_${resp.statusCode}",
                    )
            }
        }

    suspend fun postRosterSync(
        peerDeviceId: String,
        endpoint: String,
        channelGeneration: Long,
        requestJson: String,
    ): Result<String> =
        sendEncryptedRequest(
            peerDeviceId = peerDeviceId,
            endpoint = endpoint,
            method = "POST",
            path = "/sync/v4/roster/sync",
            bodyBytes = requestJson.encodeToByteArray(),
            channelGeneration = channelGeneration,
        ).map { it.bodyAsText() }

    suspend fun postGroupMerge(
        peerDeviceId: String,
        endpoint: String,
        channelGeneration: Long,
        requestJson: String,
    ): Result<String> =
        sendEncryptedRequest(
            peerDeviceId = peerDeviceId,
            endpoint = endpoint,
            method = "POST",
            path = "/sync/v4/group/merge",
            bodyBytes = requestJson.encodeToByteArray(),
            channelGeneration = channelGeneration,
        ).map { it.bodyAsText() }

    suspend fun pullPasteBatch(
        peerDeviceId: String,
        endpoint: String,
        channelGeneration: Long,
        query: String = "",
    ): Result<L1HttpResponse> =
        sendEncryptedRequest(
            peerDeviceId = peerDeviceId,
            endpoint = endpoint,
            method = "GET",
            path = "/sync/v4/pull/pasteBatch",
            query = query,
            channelGeneration = channelGeneration,
        )

    suspend fun pullFileChunk(
        peerDeviceId: String,
        endpoint: String,
        channelGeneration: Long,
        chunkIndex: Int,
        requestJson: String,
    ): Result<L1HttpResponse> =
        sendEncryptedRequest(
            peerDeviceId = peerDeviceId,
            endpoint = endpoint,
            method = "POST",
            path = "/sync/v4/pull/file",
            chunkIndex = chunkIndex,
            bodyBytes = requestJson.encodeToByteArray(),
            channelGeneration = channelGeneration,
        )

    suspend fun pullIcon(
        peerDeviceId: String,
        endpoint: String,
        channelGeneration: Long,
        source: String,
        originDeviceId: String? = null,
    ): Result<L1HttpResponse> {
        val encodedSource = source.encodeURLPathPart()
        val query =
            if (!originDeviceId.isNullOrBlank()) {
                "originDeviceId=${originDeviceId.encodeURLParameter()}"
            } else {
                ""
            }
        return sendEncryptedRequest(
            peerDeviceId = peerDeviceId,
            endpoint = endpoint,
            method = "GET",
            path = "/sync/v4/pull/icon/$encodedSource",
            query = query,
            channelGeneration = channelGeneration,
        )
    }

    fun asRosterSyncTransport(
        resolvePeerChannel: suspend (peerDeviceId: String) -> Pair<String, Long>?,
    ): RosterSyncTransport =
        PeerGossipRosterTransport { peerDeviceId, requestJson ->
            val target =
                resolvePeerChannel(peerDeviceId)
                    ?: return@PeerGossipRosterTransport Result.failure(
                        IllegalStateException("No active endpoint for peer $peerDeviceId"),
                    )
            postRosterSync(peerDeviceId, target.first, target.second, requestJson)
        }

    private suspend fun readBoundedResponseBytes(
        response: HttpResponse,
        maxBytes: Int = MAX_L1_RESPONSE_BODY_BYTES,
    ): ByteArray {
        val declared = response.headers[HttpHeaders.ContentLength]?.toLongOrNull()
        if (declared != null && declared > maxBytes.toLong()) {
            runCatching { response.bodyAsChannel().cancel(null) }
            throw L1HttpTransportException(
                413,
                "L1_RESPONSE_TOO_LARGE",
                "L1 HTTP response Content-Length ($declared) exceeds $maxBytes bytes",
            )
        }
        val channel = response.bodyAsChannel()
        val chunks = ArrayList<ByteArray>()
        var totalRead = 0
        val scratch = ByteArray(16 * 1024)
        try {
            while (true) {
                val read = channel.readAvailable(scratch, 0, scratch.size)
                if (read < 0) break
                if (read == 0) continue
                totalRead += read
                if (totalRead > maxBytes) {
                    throw L1HttpTransportException(
                        413,
                        "L1_RESPONSE_TOO_LARGE",
                        "L1 HTTP response exceeded bounded limit ($maxBytes bytes)",
                    )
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
        return out
    }

    private suspend fun readBoundedErrorBody(
        response: HttpResponse,
        maxBytes: Int = MAX_UNTRUSTED_ERROR_READ_BYTES,
    ): String {
        if (maxBytes <= 0) return ""
        val channel = response.bodyAsChannel()
        val buffer = ByteArray(maxBytes)
        var totalRead = 0
        try {
            while (totalRead < maxBytes) {
                val read = channel.readAvailable(buffer, totalRead, maxBytes - totalRead)
                if (read <= 0) break
                totalRead += read
            }
        } finally {
            runCatching { channel.cancel(null) }
        }
        return if (totalRead == 0) "" else buffer.decodeToString(startIndex = 0, endIndex = totalRead)
    }

    private fun sanitizeUntrustedPeerErrorBody(raw: String): String {
        val redacted =
            crypto
                .redactInviteUris(raw)
                .getOrElse {
                    raw.replace(Regex("npp4://v4/[^\\s\"'<>]+"), "npp4://v4/<REDACTED>")
                }
        val cleaned = redacted.replace(Regex("[\\r\\n\\t]+"), " ").trim()
        return if (cleaned.length > MAX_UNTRUSTED_ERROR_BODY_CHARS) {
            cleaned.take(MAX_UNTRUSTED_ERROR_BODY_CHARS) + "..."
        } else {
            cleaned
        }
    }

    fun close() {
        if (ownsHttpClient) {
            client.close()
        }
    }

    companion object {
        private const val MAX_UNTRUSTED_ERROR_BODY_CHARS = 256
        private const val MAX_UNTRUSTED_ERROR_READ_BYTES = 4096
        private const val MAX_L1_RESPONSE_BODY_BYTES = 32 * 1024 * 1024
    }
}
