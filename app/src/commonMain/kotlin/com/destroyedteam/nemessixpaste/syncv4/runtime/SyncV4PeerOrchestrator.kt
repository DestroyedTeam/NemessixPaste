package com.destroyedteam.nemessixpaste.syncv4.runtime

import com.destroyedteam.nemessixpaste.db.syncgroup.GroupMemberRecord
import com.destroyedteam.nemessixpaste.db.syncgroup.SyncGroupDao
import com.destroyedteam.nemessixpaste.db.syncgroup.SyncGroupRecord
import com.destroyedteam.nemessixpaste.net.routing.LegacyUpgradeHttpRequest
import com.destroyedteam.nemessixpaste.net.routing.LegacyUpgradeHttpResponse
import com.destroyedteam.nemessixpaste.net.routing.PairingMergeExchangeRequest
import com.destroyedteam.nemessixpaste.net.routing.PairingMergeExchangeResponse
import com.destroyedteam.nemessixpaste.secure.SecureStore
import com.destroyedteam.nemessixpaste.syncv4.group.LegacyBridgePeerView
import com.destroyedteam.nemessixpaste.syncv4.group.SyncGroupService
import com.destroyedteam.nemessixpaste.syncv4.pairing.DefaultPairingV4Coordinator
import com.destroyedteam.nemessixpaste.utils.DateUtils
import com.destroyedteam.nemessixpaste.utils.getCodecsUtils
import dev.whyoleg.cryptography.CryptographyProvider
import dev.whyoleg.cryptography.algorithms.AES
import io.github.oshai.kotlinlogging.KotlinLogging
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.DefaultRequest
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

@Serializable
private data class LegacyUpgradePlainRequest(
    val legacyAppInstanceId: String,
    val peerDeviceId: String,
    val verificationCode: String,
    val groupId: String? = null,
    val inviterEndpoints: List<String> = emptyList(),
    val inviterSignPubB64: String? = null,
    val groupName: String? = null,
    val eventsJson: List<String> = emptyList(),
    val wrappedGskJson: String? = null,
    val groupHintKeyB64: String? = null,
)

@Serializable
private data class LegacyUpgradePlainResponse(
    val deviceId: String,
    val legacyAppInstanceId: String,
    val groupId: String? = null,
    val groupName: String? = null,
    val joinIntentJson: String? = null,
)

@Serializable
private data class PairingMergePlainRequest(
    val action: String, // "PROPOSE" | "COMMIT"
    val sessionId: String,
    val remoteGroupId: String,
    val remoteEventsJson: List<String>,
    val winnerGroupId: String? = null,
    val remoteCoSignerDeviceId: String? = null,
    val remoteCoSignerSignPubB64: String? = null,
    val remoteCoSignatureB64: String? = null,
    val groupHintKeyB64: String? = null,
    val remoteEndpoints: List<String> = emptyList(),
)

@Serializable
private data class PairingMergePlainResponse(
    val winnerGroupId: String? = null,
    val loserGroupId: String? = null,
    val localGroupId: String? = null,
    val localEventsJson: List<String> = emptyList(),
    val coSignerDeviceId: String? = null,
    val coSignerSignPubB64: String? = null,
    val coSignatureB64: String? = null,
    val mergedGroupId: String? = null,
    val mergedEventsJson: List<String> = emptyList(),
    val groupHintKeyB64: String? = null,
    val activeKeyEpoch: Long? = null,
)

/**
 * Coordinates cross-peer SyncGroup v4 control flows over AES-256-GCM authenticated channels
 * (`M1B-G-02`, `M1B-G-06`, `R2-P0-01`, `R2-P0-02`):
 *
 * 1. **Legacy v2/v3 -> SyncGroup v4 1-Click Upgrade (`POST /sync/v4/legacy/upgrade`)**:
 *    - Already-migrated `legacyAppInstanceId` ALWAYS returns `426 UPGRADE_REQUIRED`.
 *    - Requires existing legacy paired ECDH keypair in [SecureStore] AND mandatory non-empty 6-digit
 *      `verificationCode` bound into an AES-256-GCM channel (ZERO plaintext `groupHintKeyB64`).
 *    - Requires explicit 1-click user confirmation on BOTH devices before signing `JoinIntent` or
 *      calling `adoptProvisionEnvelope`.
 *
 * 2. **Dual-Admin `GROUP_MERGE` (`POST /sync/v4/pairing/merge`)**:
 *    - NEVER accepts `windowOpen == true` alone.
 *    - Strictly bound to a SPAKE2 `confirmB`-verified [DefaultPairingV4Coordinator] merge session
 *      (`AES-256-GCM` key derived from `spakeTranscriptHash` + `sessionId` + sorted identities).
 *    - Requires explicit local admin confirmation (`resolvePendingMerge`) matching exact
 *      `(sessionId, remoteGroupId, winnerGroupId)` on BOTH admins; one-time consumed and zeroized.
 *    - `PROPOSE` / `COMMIT` payloads, `mergedEventsJson`, and `groupHintKeyB64` are 100% AEAD encrypted.
 */
class SyncV4PeerOrchestrator(
    private val syncGroupService: SyncGroupService,
    private val syncGroupDao: SyncGroupDao,
    private val pairingCoordinatorProvider: () -> DefaultPairingV4Coordinator?,
    private val secureStoreProvider: () -> SecureStore? = { null },
    private val localLegacyAppInstanceIdProvider: () -> String,
    private val localEndpointsProvider: suspend () -> List<String>,
    private val onPeerPaired: suspend (peerDeviceId: String, peerEndpoints: List<String>) -> Unit,
    httpClient: HttpClient? = null,
    private val nowMs: () -> Long = { DateUtils.nowEpochMilliseconds() },
    private val legacyRateLimitMaxPerWindow: Int = DEFAULT_LEGACY_RATE_LIMIT_MAX,
    private val legacyRateLimitWindowMs: Long = DEFAULT_LEGACY_RATE_LIMIT_WINDOW_MS,
) {
    private val logger = KotlinLogging.logger {}
    private val codecs = getCodecsUtils()
    private val aesGcm = CryptographyProvider.Default.get(AES.GCM)
    private val rateLimitMutex = Mutex()
    private val legacyRateLimitBuckets = LinkedHashMap<String, ArrayDeque<Long>>()
    private val legacyPhase2Mutex = Mutex()
    private val inFlightLegacyPhase2 = HashSet<String>()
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
                connectTimeoutMillis = 5_000L
                socketTimeoutMillis = 15_000L
                requestTimeoutMillis = 15_000L
            }
        }

    // =========================================================================
    // 1. Authenticated AEAD Legacy v2/v3 -> SyncGroup v4 Upgrade (R2-P0-02)
    // =========================================================================

    private suspend fun allowLegacyUpgradeRequest(
        sourceIp: String,
        remoteLegacyId: String,
    ): Boolean {
        val now = nowMs()
        val windowStart = now - legacyRateLimitWindowMs
        val keys =
            listOf(
                "ip:${sourceIp.trim().ifEmpty { "unknown" }}",
                "peer:${remoteLegacyId.trim().ifEmpty { "unknown" }}",
            )
        return rateLimitMutex.withLock {
            val iter = legacyRateLimitBuckets.entries.iterator()
            while (iter.hasNext()) {
                val deque = iter.next().value
                while (deque.isNotEmpty() && deque.first() <= windowStart) {
                    deque.removeFirst()
                }
                if (deque.isEmpty()) {
                    iter.remove()
                }
            }
            for (key in keys) {
                val deque = legacyRateLimitBuckets[key]
                if (deque != null && deque.size >= legacyRateLimitMaxPerWindow) {
                    return@withLock false
                }
            }
            for (key in keys) {
                while (legacyRateLimitBuckets.size >= MAX_RATE_LIMIT_KEYS &&
                    !legacyRateLimitBuckets.containsKey(key)
                ) {
                    val oldestKey = legacyRateLimitBuckets.keys.firstOrNull() ?: break
                    legacyRateLimitBuckets.remove(oldestKey)
                }
                val deque = legacyRateLimitBuckets.getOrPut(key) { ArrayDeque() }
                deque.addLast(now)
            }
            true
        }
    }

    suspend fun handleIncomingLegacyUpgradeRequest(
        sourceIp: String,
        request: LegacyUpgradeHttpRequest,
    ): LegacyUpgradeHttpResponse {
        val remoteLegacyId = request.legacyAppInstanceId.trim()
        if (!allowLegacyUpgradeRequest(sourceIp, remoteLegacyId)) {
            logger.warn {
                "Rate-limited /sync/v4/legacy/upgrade for legacyAppInstanceId=$remoteLegacyId ip=$sourceIp"
            }
            return LegacyUpgradeHttpResponse(
                ok = false,
                errorCode = "LEGACY_UPGRADE_RATE_LIMITED",
                message = "Too many legacy upgrade requests; please retry later",
            )
        }
        syncGroupService.ensureInitialized()
        if (remoteLegacyId.isBlank() || request.ciphertextB64.isBlank() || request.phase !in 1..2) {
            return LegacyUpgradeHttpResponse(
                ok = false,
                errorCode = "LEGACY_UPGRADE_UNAUTHORIZED",
                message = "Malformed encrypted legacy upgrade envelope",
            )
        }

        // Do NOT expose migration state (426) before authenticating legacy ECDH + AEAD!
        val isKnownLegacyPeer =
            syncGroupService.isLegacyBridgePeer(remoteLegacyId) ||
                syncGroupService.isLegacyMigratedToV4(remoteLegacyId)
        if (!isKnownLegacyPeer) {
            logger.warn {
                "Rejected /sync/v4/legacy/upgrade from unknown legacyAppInstanceId=$remoteLegacyId ip=$sourceIp"
            }
            return LegacyUpgradeHttpResponse(
                ok = false,
                errorCode = "LEGACY_UPGRADE_UNAUTHORIZED",
                message = "Caller is not a paired legacy peer",
            )
        }

        val secureStore =
            secureStoreProvider()
                ?: return LegacyUpgradeHttpResponse(
                    ok = false,
                    errorCode = "LEGACY_UPGRADE_UNAUTHORIZED",
                    message = "Legacy SecureStore is unavailable for cryptographic peer authentication",
                )
        if (!secureStore.existCryptPublicKey(remoteLegacyId)) {
            logger.warn {
                "Rejected /sync/v4/legacy/upgrade from $remoteLegacyId ip=$sourceIp: missing legacy paired public key"
            }
            return LegacyUpgradeHttpResponse(
                ok = false,
                errorCode = "LEGACY_UPGRADE_UNAUTHORIZED",
                message = "Caller has no paired legacy cryptographic key",
            )
        }

        val expectedCode =
            syncGroupService
                .expectedLegacyUpgradeVerificationCode(remoteLegacyId)
                ?.takeIf { it.length == 6 && it.all(Char::isDigit) }
                ?: return LegacyUpgradeHttpResponse(
                    ok = false,
                    errorCode = "LEGACY_UPGRADE_UNAUTHORIZED",
                    message = "Unable to derive expected 6-digit upgrade verification code",
                )

        val localLegacyId = localLegacyAppInstanceIdProvider()
        val aeadKey =
            runCatching {
                deriveLegacyUpgradeAeadKey(
                    secureStore = secureStore,
                    localLegacyId = localLegacyId,
                    remoteLegacyId = remoteLegacyId,
                    verificationCode = expectedCode,
                )
            }.getOrElse { err ->
                logger.warn(err) { "Legacy upgrade key derivation failed for $remoteLegacyId ip=$sourceIp" }
                return LegacyUpgradeHttpResponse(
                    ok = false,
                    errorCode = "LEGACY_UPGRADE_UNAUTHORIZED",
                    message = "Legacy cryptographic peer authentication failed",
                )
            }

        try {
            val reqAad = legacyUpgradeAad("REQ", request.phase, remoteLegacyId, localLegacyId)
            val plainBytes =
                runCatching {
                    decryptAead(aeadKey, codecs.base64Decode(request.ciphertextB64), reqAad)
                }.getOrElse {
                    logger.warn {
                        "Rejected /sync/v4/legacy/upgrade AEAD decrypt failure from $remoteLegacyId ip=$sourceIp"
                    }
                    return LegacyUpgradeHttpResponse(
                        ok = false,
                        errorCode = "LEGACY_UPGRADE_UNAUTHORIZED",
                        message = "Legacy key or 6-digit verification code authentication failed",
                    )
                }

            val plainReq =
                runCatching { json.decodeFromString<LegacyUpgradePlainRequest>(plainBytes.decodeToString()) }
                    .getOrNull()
                    ?: return LegacyUpgradeHttpResponse(
                        ok = false,
                        errorCode = "LEGACY_UPGRADE_BAD_REQUEST",
                        message = "Invalid decrypted legacy upgrade payload",
                    )

            if (plainReq.legacyAppInstanceId != remoteLegacyId ||
                plainReq.peerDeviceId.isBlank() ||
                plainReq.verificationCode.isBlank() ||
                !constantTimeStringEquals(plainReq.verificationCode, expectedCode)
            ) {
                return LegacyUpgradeHttpResponse(
                    ok = false,
                    errorCode = "LEGACY_UPGRADE_FORBIDDEN",
                    message = "Legacy upgrade identity or mandatory 6-digit verification code mismatch",
                )
            }

            // Authenticated already-migrated peer MUST receive 426 UPGRADE_REQUIRED (post-AEAD, zero oracle).
            if (syncGroupService.isLegacyMigratedToV4(remoteLegacyId)) {
                return LegacyUpgradeHttpResponse(
                    ok = false,
                    errorCode = "UPGRADE_REQUIRED",
                    message = "Peer $remoteLegacyId is already migrated to SyncGroup v4",
                )
            }

            // Mandatory explicit 1-click user confirmation on receiver before signing JoinIntent or adopting group!
            if (!syncGroupService.isLegacyV2ToV4UpgradeApproved(remoteLegacyId, expectedCode)) {
                syncGroupService.recordIncomingLegacyUpgradePrompt(remoteLegacyId, plainReq.peerDeviceId)
                return LegacyUpgradeHttpResponse(
                    ok = false,
                    errorCode = "LEGACY_UPGRADE_APPROVAL_REQUIRED",
                    message = "Receiver user must explicitly confirm 1-Click Legacy Upgrade before proceeding",
                )
            }

            val localIdentity = syncGroupService.getLocalIdentity()
            val respAad = legacyUpgradeAad("RESP", request.phase, localLegacyId, remoteLegacyId)

            if (request.phase == 1) {
                val targetGroupId = plainReq.groupId?.takeIf { it.isNotBlank() }
                val inviterSignPub = plainReq.inviterSignPubB64?.takeIf { it.isNotBlank() }
                if (targetGroupId == null || inviterSignPub == null) {
                    return LegacyUpgradeHttpResponse(
                        ok = false,
                        errorCode = "LEGACY_UPGRADE_BAD_REQUEST",
                        message = "groupId and inviterSignPubB64 are required for Phase 1 legacy upgrade",
                    )
                }
                val joinIntent =
                    syncGroupService
                        .buildLocalUpgradeJoinIntentJson(
                            targetGroupId = targetGroupId,
                            inviterDeviceId = plainReq.peerDeviceId,
                            inviterSignPubB64 = inviterSignPub,
                            requestedRole = GroupMemberRecord.ROLE_ADMIN,
                        ).getOrElse { err ->
                            return LegacyUpgradeHttpResponse(
                                ok = false,
                                errorCode = "LEGACY_UPGRADE_JOIN_INTENT_FAILED",
                                message = err.message ?: "Failed to build JoinIntent",
                            )
                        }
                val plainResp =
                    LegacyUpgradePlainResponse(
                        deviceId = localIdentity.deviceId,
                        legacyAppInstanceId = localLegacyId,
                        groupId = targetGroupId,
                        joinIntentJson = joinIntent,
                    )
                val sealedResp = encryptAead(aeadKey, json.encodeToString(plainResp).encodeToByteArray(), respAad)
                return LegacyUpgradeHttpResponse(
                    ok = true,
                    ciphertextB64 = codecs.base64Encode(sealedResp),
                )
            }

            // Phase 2: Adopt encrypted GroupProvisionEnvelope and consume one-time local approval atomically
            val groupHintKeyB64 =
                plainReq.groupHintKeyB64?.takeIf { it.isNotBlank() }
                    ?: return LegacyUpgradeHttpResponse(
                        ok = false,
                        errorCode = "LEGACY_UPGRADE_BAD_REQUEST",
                        message = "groupHintKeyB64 is required for Phase 2 legacy upgrade",
                    )
            if (plainReq.eventsJson.isEmpty()) {
                return LegacyUpgradeHttpResponse(
                    ok = false,
                    errorCode = "LEGACY_UPGRADE_BAD_REQUEST",
                    message = "eventsJson is required for Phase 2 legacy upgrade",
                )
            }

            // Phase 2: Atomically claim single-use approval & in-flight slot BEFORE mutating SyncGroup (R3-P1-03).
            val phase2Reject: LegacyUpgradeHttpResponse? =
                legacyPhase2Mutex.withLock {
                    if (syncGroupService.isLegacyMigratedToV4(remoteLegacyId)) {
                        return@withLock LegacyUpgradeHttpResponse(
                            ok = false,
                            errorCode = "UPGRADE_REQUIRED",
                            message = "Peer $remoteLegacyId is already migrated to SyncGroup v4",
                        )
                    }
                    if (remoteLegacyId in inFlightLegacyPhase2) {
                        return@withLock LegacyUpgradeHttpResponse(
                            ok = false,
                            errorCode = "LEGACY_UPGRADE_CONFLICT",
                            message = "Legacy v4 upgrade Phase 2 is already in progress for $remoteLegacyId",
                        )
                    }
                    if (!syncGroupService.isLegacyV2ToV4UpgradeApproved(remoteLegacyId, expectedCode)) {
                        return@withLock LegacyUpgradeHttpResponse(
                            ok = false,
                            errorCode = "LEGACY_UPGRADE_APPROVAL_REQUIRED",
                            message = "Receiver user must explicitly confirm 1-Click Legacy Upgrade before proceeding",
                        )
                    }
                    syncGroupService.consumeApprovedLegacyV2ToV4Upgrade(remoteLegacyId, expectedCode)
                    inFlightLegacyPhase2.add(remoteLegacyId)
                    null
                }
            if (phase2Reject != null) {
                return phase2Reject
            }

            val adopted =
                try {
                    val adoptedGroup =
                        syncGroupService
                            .adoptProvisionEnvelope(
                                groupName = plainReq.groupName.orEmpty(),
                                eventsJson = plainReq.eventsJson,
                                wrappedGskJson = plainReq.wrappedGskJson,
                                groupHintKeyB64 = groupHintKeyB64,
                                inviterEndpoints = plainReq.inviterEndpoints,
                                allowReplaceMultiMemberGroup = false,
                            ).getOrElse { err ->
                                // Restore approval only on recoverable adopt failure so user isn't deadlocked.
                                runCatching {
                                    syncGroupService.approveLegacyV2ToV4Upgrade(remoteLegacyId, expectedCode)
                                }
                                val code =
                                    if (err.message?.contains("MERGE_REQUIRED") == true) {
                                        "LEGACY_UPGRADE_CONFLICT"
                                    } else {
                                        "LEGACY_UPGRADE_ADOPT_FAILED"
                                    }
                                return LegacyUpgradeHttpResponse(
                                    ok = false,
                                    errorCode = code,
                                    message = err.message ?: "Failed to adopt upgraded SyncGroup v4 provision",
                                )
                            }

                    syncGroupDao.markMigratedToV4(
                        groupId = adoptedGroup.groupId,
                        deviceId = plainReq.peerDeviceId,
                        legacyAppInstanceId = remoteLegacyId,
                        updatedAt = nowMs(),
                    )
                    adoptedGroup
                } finally {
                    legacyPhase2Mutex.withLock {
                        inFlightLegacyPhase2.remove(remoteLegacyId)
                    }
                }
            syncGroupService.refreshStatusSnapshot()
            if (plainReq.inviterEndpoints.isNotEmpty()) {
                runCatching { onPeerPaired(plainReq.peerDeviceId, plainReq.inviterEndpoints) }
            }
            val plainResp =
                LegacyUpgradePlainResponse(
                    deviceId = localIdentity.deviceId,
                    legacyAppInstanceId = localLegacyId,
                    groupId = adopted.groupId,
                    groupName = adopted.groupName,
                )
            val sealedResp = encryptAead(aeadKey, json.encodeToString(plainResp).encodeToByteArray(), respAad)
            return LegacyUpgradeHttpResponse(
                ok = true,
                ciphertextB64 = codecs.base64Encode(sealedResp),
            )
        } finally {
            aeadKey.fill(0)
        }
    }

    suspend fun initiateRemoteLegacyUpgrade(legacyPeer: LegacyBridgePeerView): Result<SyncGroupRecord> =
        runCatching {
            val endpoint =
                legacyPeer.endpoint?.trim()?.takeIf { it.isNotEmpty() }
                    ?: error("Legacy peer ${legacyPeer.appInstanceId} has no reachable endpoint")
            val verificationCode =
                legacyPeer.upgradeVerificationCode
                    ?.trim()
                    ?.takeIf { it.length == 6 && it.all(Char::isDigit) }
                    ?: error("Mandatory 6-digit verification code missing for ${legacyPeer.appInstanceId}")
            val secureStore =
                secureStoreProvider()
                    ?: error("Legacy SecureStore is required to authenticate ${legacyPeer.appInstanceId}")
            require(secureStore.existCryptPublicKey(legacyPeer.appInstanceId)) {
                "Legacy peer ${legacyPeer.appInstanceId} has no paired legacy public key in SecureStore"
            }

            val activeGroup = syncGroupService.ensureInitialized()
            val identity = syncGroupService.getLocalIdentity()
            val localLegacyId = localLegacyAppInstanceIdProvider()
            val localEndpoints = localEndpointsProvider()
            val url = "${normalizeHttpBaseUrl(endpoint)}/sync/v4/legacy/upgrade"

            val aeadKey =
                deriveLegacyUpgradeAeadKey(
                    secureStore = secureStore,
                    localLegacyId = localLegacyId,
                    remoteLegacyId = legacyPeer.appInstanceId,
                    verificationCode = verificationCode,
                )
            try {
                val phase1Plain =
                    LegacyUpgradePlainRequest(
                        legacyAppInstanceId = localLegacyId,
                        peerDeviceId = identity.deviceId,
                        verificationCode = verificationCode,
                        groupId = activeGroup.groupId,
                        inviterEndpoints = localEndpoints,
                        inviterSignPubB64 = identity.signPublicKeyB64,
                    )
                val phase1Cipher =
                    encryptAead(
                        key = aeadKey,
                        plaintext = json.encodeToString(phase1Plain).encodeToByteArray(),
                        aad = legacyUpgradeAad("REQ", 1, localLegacyId, legacyPeer.appInstanceId),
                    )
                val phase1Http =
                    client.post(url) {
                        contentType(ContentType.Application.Json)
                        setBody(
                            json.encodeToString(
                                LegacyUpgradeHttpRequest(
                                    legacyAppInstanceId = localLegacyId,
                                    phase = 1,
                                    ciphertextB64 = codecs.base64Encode(phase1Cipher),
                                ),
                            ),
                        )
                    }
                val phase1Wire = json.decodeFromString<LegacyUpgradeHttpResponse>(phase1Http.bodyAsText())
                if (!phase1Http.status.isSuccess() || !phase1Wire.ok || phase1Wire.ciphertextB64.isNullOrBlank()) {
                    error(phase1Wire.errorCode ?: phase1Wire.message ?: "Phase 1 legacy upgrade failed")
                }
                val phase1RespBytes =
                    decryptAead(
                        key = aeadKey,
                        ciphertext = codecs.base64Decode(phase1Wire.ciphertextB64),
                        aad = legacyUpgradeAad("RESP", 1, legacyPeer.appInstanceId, localLegacyId),
                    )
                val phase1Resp = json.decodeFromString<LegacyUpgradePlainResponse>(phase1RespBytes.decodeToString())
                val peerDeviceId =
                    phase1Resp.deviceId.takeIf { it.isNotBlank() }
                        ?: error("Phase 1 legacy upgrade response missing deviceId")
                val joinIntentJson =
                    phase1Resp.joinIntentJson?.takeIf { it.isNotBlank() }
                        ?: error("Phase 1 legacy upgrade response missing joinIntentJson")

                val updatedGroup =
                    syncGroupService
                        .confirmLegacyV2ToV4Upgrade(
                            legacyAppInstanceId = legacyPeer.appInstanceId,
                            peerDeviceId = peerDeviceId,
                            joinIntentJson = joinIntentJson,
                        ).getOrThrow()

                val allEvents = syncGroupService.getAllRosterEventsJson()
                val groupHintKeyB64 = syncGroupService.getGroupHintKeyB64()
                val wrappedGskJson = extractLatestWrappedGskForDevice(updatedGroup.compiledRosterJson, peerDeviceId)

                val phase2Plain =
                    LegacyUpgradePlainRequest(
                        legacyAppInstanceId = localLegacyId,
                        peerDeviceId = identity.deviceId,
                        verificationCode = verificationCode,
                        groupId = updatedGroup.groupId,
                        inviterEndpoints = localEndpoints,
                        inviterSignPubB64 = identity.signPublicKeyB64,
                        groupName = updatedGroup.groupName,
                        eventsJson = allEvents,
                        wrappedGskJson = wrappedGskJson,
                        groupHintKeyB64 = groupHintKeyB64,
                    )
                val phase2Cipher =
                    encryptAead(
                        key = aeadKey,
                        plaintext = json.encodeToString(phase2Plain).encodeToByteArray(),
                        aad = legacyUpgradeAad("REQ", 2, localLegacyId, legacyPeer.appInstanceId),
                    )
                val phase2Http =
                    client.post(url) {
                        contentType(ContentType.Application.Json)
                        setBody(
                            json.encodeToString(
                                LegacyUpgradeHttpRequest(
                                    legacyAppInstanceId = localLegacyId,
                                    phase = 2,
                                    ciphertextB64 = codecs.base64Encode(phase2Cipher),
                                ),
                            ),
                        )
                    }
                val phase2Wire = json.decodeFromString<LegacyUpgradeHttpResponse>(phase2Http.bodyAsText())
                if (!phase2Http.status.isSuccess() || !phase2Wire.ok || phase2Wire.ciphertextB64.isNullOrBlank()) {
                    error(phase2Wire.errorCode ?: phase2Wire.message ?: "Phase 2 legacy upgrade adoption failed")
                }
                // Verify authenticated AEAD response from receiver
                decryptAead(
                    key = aeadKey,
                    ciphertext = codecs.base64Decode(phase2Wire.ciphertextB64),
                    aad = legacyUpgradeAad("RESP", 2, legacyPeer.appInstanceId, localLegacyId),
                )

                syncGroupService.consumeApprovedLegacyV2ToV4Upgrade(legacyPeer.appInstanceId, verificationCode)
                runCatching { onPeerPaired(peerDeviceId, listOf(endpoint)) }
                updatedGroup
            } finally {
                aeadKey.fill(0)
            }
        }

    // =========================================================================
    // 2. SPAKE2-Authenticated AEAD Dual-Admin GROUP_MERGE (R2-P0-01)
    // =========================================================================

    suspend fun handleIncomingPairingMergeExchange(
        sourceIp: String,
        request: PairingMergeExchangeRequest,
    ): PairingMergeExchangeResponse {
        syncGroupService.ensureInitialized()
        val identity = syncGroupService.getLocalIdentity()
        val activeMembers = syncGroupService.getActiveMembers()
        val localMember = activeMembers.firstOrNull { it.deviceId == identity.deviceId }
        if (localMember?.role != GroupMemberRecord.ROLE_ADMIN) {
            return PairingMergeExchangeResponse(
                ok = false,
                errorCode = "PAIRING_MERGE_FORBIDDEN",
                message = "Only a SyncGroup ADMIN can authorize GROUP_MERGE",
            )
        }

        // R2-P0-01: NEVER trust windowOpen! Require a SPAKE2 confirmB-verified merge session.
        val coordinator =
            pairingCoordinatorProvider()
                ?: return PairingMergeExchangeResponse(
                    ok = false,
                    errorCode = "PAIRING_MERGE_UNAUTHORIZED",
                    message = "Pairing coordinator unavailable",
                )
        val mergeSession =
            coordinator.getAuthenticatedMergeSession(request.sessionId)
                ?: run {
                    logger.warn {
                        "Rejected unauthenticated /sync/v4/pairing/merge for sessionId=${request.sessionId} ip=$sourceIp"
                    }
                    return PairingMergeExchangeResponse(
                        ok = false,
                        errorCode = "PAIRING_MERGE_UNAUTHORIZED",
                        message = "No SPAKE2-verified merge session exists for this sessionId",
                    )
                }

        try {
            if (request.senderDeviceId != mergeSession.peerDeviceId) {
                logger.warn {
                    "Rejected /sync/v4/pairing/merge sender mismatch: expected=${mergeSession.peerDeviceId}, got=${request.senderDeviceId}"
                }
                return PairingMergeExchangeResponse(
                    ok = false,
                    errorCode = "PAIRING_MERGE_UNAUTHORIZED",
                    message = "Merge senderDeviceId does not match SPAKE2-verified peer identity",
                )
            }

            val reqAad = pairingMergeAad("REQ", mergeSession.sessionId, request.senderDeviceId, identity.deviceId)
            val plainBytes =
                runCatching {
                    decryptAead(mergeSession.aeadKeyBytes, codecs.base64Decode(request.ciphertextB64), reqAad)
                }.getOrElse {
                    logger.warn {
                        "Rejected /sync/v4/pairing/merge AEAD authentication failure from ${request.senderDeviceId} ip=$sourceIp"
                    }
                    return PairingMergeExchangeResponse(
                        ok = false,
                        errorCode = "PAIRING_MERGE_UNAUTHORIZED",
                        message = "SPAKE2 merge AEAD authentication failed",
                    )
                }

            val plainReq =
                runCatching { json.decodeFromString<PairingMergePlainRequest>(plainBytes.decodeToString()) }
                    .getOrNull()
                    ?: return PairingMergeExchangeResponse(
                        ok = false,
                        errorCode = "PAIRING_MERGE_BAD_REQUEST",
                        message = "Invalid decrypted GROUP_MERGE request",
                    )

            if (plainReq.sessionId != mergeSession.sessionId ||
                plainReq.remoteGroupId.isBlank() ||
                plainReq.remoteEventsJson.isEmpty()
            ) {
                return PairingMergeExchangeResponse(
                    ok = false,
                    errorCode = "PAIRING_MERGE_BAD_REQUEST",
                    message = "Decrypted GROUP_MERGE payload failed session binding checks",
                )
            }

            // R2-P0-01: Mandatory explicit local admin approval on THIS device!
            val approvedWinner =
                mergeSession.approvedWinnerGroupId
                    ?: return PairingMergeExchangeResponse(
                        ok = false,
                        errorCode = DefaultPairingV4Coordinator.CODE_MERGE_AWAITING_PEER_APPROVAL,
                        message = "Local admin has not explicitly approved this GROUP_MERGE yet",
                    )

            val expectedRemoteGroup =
                if (plainReq.action.equals(ACTION_COMMIT, ignoreCase = true) &&
                    plainReq.remoteGroupId == approvedWinner &&
                    approvedWinner == mergeSession.remoteGroupId
                ) {
                    mergeSession.remoteGroupId
                } else {
                    mergeSession.remoteGroupId
                }
            if (plainReq.remoteGroupId != expectedRemoteGroup) {
                return PairingMergeExchangeResponse(
                    ok = false,
                    errorCode = "PAIRING_MERGE_FORBIDDEN",
                    message = "Remote groupId does not match SPAKE2-bound merge session",
                )
            }

            val requestedWinner = plainReq.winnerGroupId?.trim()?.takeIf { it.isNotEmpty() }
            if (requestedWinner != null && requestedWinner != approvedWinner) {
                return PairingMergeExchangeResponse(
                    ok = false,
                    errorCode = "PAIRING_MERGE_FORBIDDEN",
                    message =
                        "Requested winnerGroupId=$requestedWinner does not match locally approved $approvedWinner",
                )
            }

            val respAad = pairingMergeAad("RESP", mergeSession.sessionId, identity.deviceId, request.senderDeviceId)
            return when (plainReq.action.trim().uppercase()) {
                ACTION_PROPOSE -> {
                    syncGroupService
                        .signGroupMergeProposal(
                            winnerGroupId = approvedWinner,
                            remoteGroupId = plainReq.remoteGroupId,
                            remoteEventsJson = plainReq.remoteEventsJson,
                        ).fold(
                            onSuccess = { cosig ->
                                val plainResp =
                                    PairingMergePlainResponse(
                                        winnerGroupId = cosig.winnerGroupId,
                                        loserGroupId = cosig.loserGroupId,
                                        localGroupId = cosig.localGroupId,
                                        localEventsJson = cosig.localEventsJson,
                                        coSignerDeviceId = cosig.coSignerDeviceId,
                                        coSignerSignPubB64 = cosig.coSignerSignPubB64,
                                        coSignatureB64 = cosig.coSignatureB64,
                                    )
                                val sealed =
                                    encryptAead(
                                        mergeSession.aeadKeyBytes,
                                        json.encodeToString(plainResp).encodeToByteArray(),
                                        respAad,
                                    )
                                PairingMergeExchangeResponse(
                                    ok = true,
                                    ciphertextB64 = codecs.base64Encode(sealed),
                                )
                            },
                            onFailure = { err ->
                                PairingMergeExchangeResponse(
                                    ok = false,
                                    errorCode = "PAIRING_MERGE_PROPOSE_FAILED",
                                    message = err.message ?: "Failed to sign merge proposal",
                                )
                            },
                        )
                }

                ACTION_COMMIT -> {
                    val coSignerDeviceId = plainReq.remoteCoSignerDeviceId
                    val coSignerSignPub = plainReq.remoteCoSignerSignPubB64
                    val coSig = plainReq.remoteCoSignatureB64
                    if (coSignerDeviceId.isNullOrBlank() ||
                        coSignerSignPub.isNullOrBlank() ||
                        coSig.isNullOrBlank() ||
                        coSignerDeviceId != mergeSession.peerDeviceId
                    ) {
                        return PairingMergeExchangeResponse(
                            ok = false,
                            errorCode = "PAIRING_MERGE_FORBIDDEN",
                            message = "Co-signature identity does not match SPAKE2-verified peer",
                        )
                    }
                    // R3-P1-03: Atomically claim single-use merge session BEFORE mutating SyncGroup!
                    val claimedSession =
                        coordinator.tryClaimMergeSessionForCommit(mergeSession.sessionId)
                            ?: return PairingMergeExchangeResponse(
                                ok = false,
                                errorCode = "PAIRING_MERGE_CONFLICT",
                                message = "GROUP_MERGE commit is already in progress or completed",
                            )
                    try {
                        syncGroupService
                            .executeGroupMerge(
                                remoteGroupId = plainReq.remoteGroupId,
                                remoteEventsJson = plainReq.remoteEventsJson,
                                remoteCoSignerDeviceId = coSignerDeviceId,
                                remoteCoSignerSignPubB64 = coSignerSignPub,
                                remoteCoSignatureB64 = coSig,
                                winnerGroupId = approvedWinner,
                            ).fold(
                                onSuccess = { merged ->
                                    val plainResp =
                                        PairingMergePlainResponse(
                                            mergedGroupId = merged.groupId,
                                            mergedEventsJson = syncGroupService.getAllRosterEventsJson(),
                                            groupHintKeyB64 = syncGroupService.getGroupHintKeyB64(),
                                            activeKeyEpoch = merged.activeKeyEpoch,
                                        )
                                    val sealed =
                                        encryptAead(
                                            claimedSession.aeadKeyBytes,
                                            json.encodeToString(plainResp).encodeToByteArray(),
                                            respAad,
                                        )
                                    coordinator.consumeAuthenticatedMergeSession(mergeSession.sessionId)
                                    if (plainReq.remoteEndpoints.isNotEmpty()) {
                                        runCatching { onPeerPaired(coSignerDeviceId, plainReq.remoteEndpoints) }
                                    }
                                    PairingMergeExchangeResponse(
                                        ok = true,
                                        ciphertextB64 = codecs.base64Encode(sealed),
                                    )
                                },
                                onFailure = { err ->
                                    coordinator.releaseMergeSessionCommitClaim(mergeSession.sessionId)
                                    PairingMergeExchangeResponse(
                                        ok = false,
                                        errorCode = "PAIRING_MERGE_COMMIT_FAILED",
                                        message = err.message ?: "Failed to commit GROUP_MERGE",
                                    )
                                },
                            )
                    } finally {
                        claimedSession.zeroize()
                    }
                }

                else ->
                    PairingMergeExchangeResponse(
                        ok = false,
                        errorCode = "PAIRING_MERGE_BAD_REQUEST",
                        message = "Unknown pairing merge action=${plainReq.action}",
                    )
            }
        } finally {
            mergeSession.zeroize()
        }
    }

    suspend fun executeRemoteGroupMerge(
        targetEndpoint: String,
        winnerGroupId: String? = null,
        sessionId: String? = null,
    ): Result<SyncGroupRecord> =
        runCatching {
            val coordinator =
                pairingCoordinatorProvider()
                    ?: error("PAIRING_MERGE_UNAUTHORIZED: Pairing coordinator unavailable")
            val effectiveSessionId =
                sessionId?.trim()?.takeIf { it.isNotEmpty() }
                    ?: coordinator.state.value.pendingMerge
                        ?.sessionId
                    ?: error("PAIRING_MERGE_UNAUTHORIZED: SPAKE2-verified merge session required")
            val mergeSession =
                coordinator.getAuthenticatedMergeSession(effectiveSessionId)
                    ?: error(
                        "PAIRING_MERGE_UNAUTHORIZED: No active SPAKE2-verified merge session for $effectiveSessionId",
                    )

            try {
                val approvedWinner =
                    mergeSession.approvedWinnerGroupId
                        ?: error("PAIRING_MERGE_FORBIDDEN: Local admin approval required before GROUP_MERGE")
                val requestedWinner = winnerGroupId?.trim()?.takeIf { it.isNotEmpty() } ?: approvedWinner
                require(requestedWinner == approvedWinner) {
                    "PAIRING_MERGE_FORBIDDEN: Requested winnerGroupId=$requestedWinner differs from approved $approvedWinner"
                }

                val localGroup = syncGroupService.ensureInitialized()
                val localIdentity = syncGroupService.getLocalIdentity()
                val localEvents = syncGroupService.getAllRosterEventsJson()
                val localEndpoints = localEndpointsProvider()
                val url = "${normalizeHttpBaseUrl(targetEndpoint)}/sync/v4/pairing/merge"
                val reqAad =
                    pairingMergeAad("REQ", effectiveSessionId, localIdentity.deviceId, mergeSession.peerDeviceId)
                val respAad =
                    pairingMergeAad("RESP", effectiveSessionId, mergeSession.peerDeviceId, localIdentity.deviceId)

                suspend fun sendEncryptedMerge(plainReq: PairingMergePlainRequest): PairingMergePlainResponse {
                    val sealed =
                        encryptAead(
                            mergeSession.aeadKeyBytes,
                            json.encodeToString(plainReq).encodeToByteArray(),
                            reqAad,
                        )
                    val httpResp =
                        client.post(url) {
                            contentType(ContentType.Application.Json)
                            setBody(
                                json.encodeToString(
                                    PairingMergeExchangeRequest(
                                        sessionId = effectiveSessionId,
                                        senderDeviceId = localIdentity.deviceId,
                                        ciphertextB64 = codecs.base64Encode(sealed),
                                    ),
                                ),
                            )
                        }
                    val wireResp = json.decodeFromString<PairingMergeExchangeResponse>(httpResp.bodyAsText())
                    if (!httpResp.status.isSuccess() || !wireResp.ok || wireResp.ciphertextB64.isNullOrBlank()) {
                        error(wireResp.errorCode ?: wireResp.message ?: "Remote GROUP_MERGE request failed")
                    }
                    val decrypted =
                        decryptAead(
                            mergeSession.aeadKeyBytes,
                            codecs.base64Decode(wireResp.ciphertextB64),
                            respAad,
                        )
                    return json.decodeFromString<PairingMergePlainResponse>(decrypted.decodeToString())
                }

                val proposeResp =
                    sendEncryptedMerge(
                        PairingMergePlainRequest(
                            action = ACTION_PROPOSE,
                            sessionId = effectiveSessionId,
                            remoteGroupId = localGroup.groupId,
                            remoteEventsJson = localEvents,
                            winnerGroupId = approvedWinner,
                            remoteEndpoints = localEndpoints,
                        ),
                    )

                val remoteGroupId =
                    proposeResp.localGroupId?.takeIf { it.isNotBlank() }
                        ?: error("Remote PROPOSE missing localGroupId")
                val remoteEvents =
                    proposeResp.localEventsJson.takeIf { it.isNotEmpty() }
                        ?: error("Remote PROPOSE missing localEventsJson")
                val remoteCoSignerId =
                    proposeResp.coSignerDeviceId?.takeIf { it.isNotBlank() }
                        ?: error("Remote PROPOSE missing coSignerDeviceId")
                require(remoteCoSignerId == mergeSession.peerDeviceId) {
                    "Remote PROPOSE coSignerDeviceId does not match SPAKE2-verified peer"
                }
                val remoteCoSignerPub =
                    proposeResp.coSignerSignPubB64?.takeIf { it.isNotBlank() }
                        ?: error("Remote PROPOSE missing coSignerSignPubB64")
                val remoteCoSig =
                    proposeResp.coSignatureB64?.takeIf { it.isNotBlank() }
                        ?: error("Remote PROPOSE missing coSignatureB64")

                val localCoSig =
                    syncGroupService
                        .signGroupMergeProposal(
                            winnerGroupId = approvedWinner,
                            remoteGroupId = remoteGroupId,
                            remoteEventsJson = remoteEvents,
                        ).getOrThrow()

                val mergedGroup =
                    if (localCoSig.winnerGroupId == localGroup.groupId) {
                        val committedLocal =
                            syncGroupService
                                .executeGroupMerge(
                                    remoteGroupId = remoteGroupId,
                                    remoteEventsJson = remoteEvents,
                                    remoteCoSignerDeviceId = remoteCoSignerId,
                                    remoteCoSignerSignPubB64 = remoteCoSignerPub,
                                    remoteCoSignatureB64 = remoteCoSig,
                                    winnerGroupId = approvedWinner,
                                ).getOrThrow()
                        val mergedEvents = syncGroupService.getAllRosterEventsJson()
                        sendEncryptedMerge(
                            PairingMergePlainRequest(
                                action = ACTION_COMMIT,
                                sessionId = effectiveSessionId,
                                remoteGroupId = committedLocal.groupId,
                                remoteEventsJson = mergedEvents,
                                winnerGroupId = approvedWinner,
                                remoteCoSignerDeviceId = localCoSig.coSignerDeviceId,
                                remoteCoSignerSignPubB64 = localCoSig.coSignerSignPubB64,
                                remoteCoSignatureB64 = localCoSig.coSignatureB64,
                                groupHintKeyB64 = syncGroupService.getGroupHintKeyB64(),
                                remoteEndpoints = localEndpoints,
                            ),
                        )
                        committedLocal
                    } else {
                        val commitResp =
                            sendEncryptedMerge(
                                PairingMergePlainRequest(
                                    action = ACTION_COMMIT,
                                    sessionId = effectiveSessionId,
                                    remoteGroupId = localGroup.groupId,
                                    remoteEventsJson = localEvents,
                                    winnerGroupId = approvedWinner,
                                    remoteCoSignerDeviceId = localCoSig.coSignerDeviceId,
                                    remoteCoSignerSignPubB64 = localCoSig.coSignerSignPubB64,
                                    remoteCoSignatureB64 = localCoSig.coSignatureB64,
                                    remoteEndpoints = localEndpoints,
                                ),
                            )
                        val winningEvents =
                            commitResp.mergedEventsJson.takeIf { it.isNotEmpty() }
                                ?: error("Remote winner COMMIT missing mergedEventsJson")
                        syncGroupService
                            .executeGroupMerge(
                                remoteGroupId = remoteGroupId,
                                remoteEventsJson = winningEvents,
                                remoteCoSignerDeviceId = remoteCoSignerId,
                                remoteCoSignerSignPubB64 = remoteCoSignerPub,
                                remoteCoSignatureB64 = remoteCoSig,
                                winnerGroupId = approvedWinner,
                            ).getOrThrow()
                    }

                coordinator.consumeAuthenticatedMergeSession(effectiveSessionId)
                runCatching { onPeerPaired(remoteCoSignerId, listOf(targetEndpoint)) }
                mergedGroup
            } finally {
                mergeSession.zeroize()
            }
        }

    fun close() {
        if (ownsHttpClient) {
            client.close()
        }
    }

    private suspend fun deriveLegacyUpgradeAeadKey(
        secureStore: SecureStore,
        localLegacyId: String,
        remoteLegacyId: String,
        verificationCode: String,
    ): ByteArray {
        val processor = secureStore.getMessageProcessor(remoteLegacyId)
        val sortedIds = listOf(localLegacyId, remoteLegacyId).sorted().joinToString("|")
        val material = "np-v4-legacy-upgrade-aead-v1|$sortedIds|$verificationCode".encodeToByteArray()
        return processor.authenticationCode(material)
    }

    private suspend fun encryptAead(
        key: ByteArray,
        plaintext: ByteArray,
        aad: ByteArray,
    ): ByteArray {
        val decoded = aesGcm.keyDecoder().decodeFromByteArray(AES.Key.Format.RAW, key)
        return decoded.cipher().encrypt(plaintext = plaintext, associatedData = aad)
    }

    private suspend fun decryptAead(
        key: ByteArray,
        ciphertext: ByteArray,
        aad: ByteArray,
    ): ByteArray {
        val decoded = aesGcm.keyDecoder().decodeFromByteArray(AES.Key.Format.RAW, key)
        return decoded.cipher().decrypt(ciphertext = ciphertext, associatedData = aad)
    }

    private fun legacyUpgradeAad(
        direction: String,
        phase: Int,
        senderLegacyId: String,
        targetLegacyId: String,
    ): ByteArray = "np-v4-legacy-upgrade-$direction|phase=$phase|$senderLegacyId|$targetLegacyId".encodeToByteArray()

    private fun pairingMergeAad(
        direction: String,
        sessionId: String,
        senderDeviceId: String,
        targetDeviceId: String,
    ): ByteArray = "np-v4-pairing-merge-$direction|$sessionId|$senderDeviceId|$targetDeviceId".encodeToByteArray()

    private fun constantTimeStringEquals(
        a: String,
        b: String,
    ): Boolean {
        val ba = a.encodeToByteArray()
        val bb = b.encodeToByteArray()
        var diff = ba.size xor bb.size
        val len = minOf(ba.size, bb.size)
        for (i in 0 until len) {
            diff = diff or (ba[i].toInt() xor bb[i].toInt())
        }
        return diff == 0
    }

    private fun normalizeHttpBaseUrl(endpoint: String): String {
        val trimmed = endpoint.trim().removeSuffix("/")
        return if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
            trimmed
        } else {
            "http://$trimmed"
        }
    }

    private fun extractLatestWrappedGskForDevice(
        compiledRosterJson: String,
        deviceId: String,
    ): String? =
        runCatching {
            val obj = json.parseToJsonElement(compiledRosterJson).jsonObject
            val activeEventId = obj["activeKeyEventId"]?.jsonPrimitive?.content ?: return null
            val rotations = obj["validKeyRotations"]?.jsonArray ?: return null
            val activeRot =
                rotations
                    .firstOrNull { it.jsonObject["keyEventId"]?.jsonPrimitive?.content == activeEventId }
                    ?.jsonObject
                    ?: return null
            activeRot["wrappedGskByDevice"]?.jsonObject?.get(deviceId)?.toString()
        }.getOrNull()

    companion object {
        const val ACTION_PROPOSE = "PROPOSE"
        const val ACTION_COMMIT = "COMMIT"
        const val DEFAULT_LEGACY_RATE_LIMIT_MAX = 12
        const val DEFAULT_LEGACY_RATE_LIMIT_WINDOW_MS = 60_000L
        private const val MAX_RATE_LIMIT_KEYS = 256
    }
}
