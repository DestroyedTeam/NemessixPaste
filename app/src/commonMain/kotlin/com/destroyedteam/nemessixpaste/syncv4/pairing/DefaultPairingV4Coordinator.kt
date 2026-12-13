package com.destroyedteam.nemessixpaste.syncv4.pairing

import com.destroyedteam.nemessixpaste.net.PasteBonjourService
import com.destroyedteam.nemessixpaste.syncv4.contracts.PairingV4BeaconSource
import com.destroyedteam.nemessixpaste.syncv4.crypto.SyncV4CryptoGateway
import com.destroyedteam.nemessixpaste.syncv4.discovery.LocalPairingV4Beacon
import com.destroyedteam.nemessixpaste.syncv4.group.SyncGroupService
import com.destroyedteam.nemessixpaste.syncv4.l1.L1HttpCryptoHelper
import com.destroyedteam.nemessixpaste.utils.DateUtils
import com.destroyedteam.nemessixpaste.utils.getCodecsUtils
import dev.whyoleg.cryptography.CryptographyProvider
import dev.whyoleg.cryptography.algorithms.HMAC
import dev.whyoleg.cryptography.algorithms.SHA256
import dev.whyoleg.cryptography.random.CryptographyRandom
import io.github.oshai.kotlinlogging.KotlinLogging
import io.ktor.client.*
import io.ktor.client.engine.cio.*
import io.ktor.client.plugins.*
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import io.ktor.http.content.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import kotlin.time.Duration.Companion.milliseconds

@Serializable
data class PairingV4ErrorBody(
    val ok: Boolean = false,
    val errorCode: String,
    val message: String,
    val retryAfterMs: Long? = null,
    val helloCookie: String? = null,
    val remainingPinAttempts: Int? = null,
    val revocationSignatureB64: String? = null,
)

@Serializable
data class PairingV4InfoResponse(
    val ok: Boolean = true,
    val protocolVersion: Int = 4,
    val sessionIdB64: String,
    val aDeviceId: String,
    val aDeviceName: String,
    val aSignPubB64: String,
    val aKxPubB64: String,
    val aGroupId: String,
    val aGroupName: String,
    val aMemberCount: Int,
    val aRosterHeadHashes: List<String>,
    val joinMode: String,
    val expiresAtMs: Long,
)

@Serializable
data class PairingV4HelloRequest(
    val sessionIdB64: String,
    val bDeviceId: String,
    val bSignPubB64: String,
    val bKxPubB64: String,
    val pAB64: String,
    val nonceBB64: String,
    val authMethod: String = "PIN", // "PIN" | "TOKEN"
    val helloCookie: String? = null,
)

@Serializable
data class PairingV4HelloResponse(
    val ok: Boolean = true,
    val attemptId: String,
    val aDeviceId: String,
    val aDeviceName: String,
    val aSignPubB64: String,
    val aKxPubB64: String,
    val aGroupId: String,
    val aGroupName: String,
    val aRosterHeadHashes: List<String>,
    val pBB64: String,
    val nonceAB64: String,
    val aSigB64: String,
    val expiresAtMs: Long,
)

@Serializable
data class PairingV4VerifyRequest(
    val attemptId: String,
    val sessionIdB64: String,
    val bDeviceId: String,
    val confirmBB64: String,
    val joinIntent: JsonElement,
    val deviceContextCiphertextB64: String,
)

@Serializable
data class PairingV4VerifyResponse(
    val ok: Boolean = true,
    val confirmAB64: String,
    val provisionCiphertextB64: String,
)

@Serializable
data class PairingV4AckRequest(
    val attemptId: String,
    val sessionIdB64: String,
    val receiptMacB64: String,
)

@Serializable
data class PairingV4AckResponse(
    val ok: Boolean = true,
    val verified: Boolean,
)

@Serializable
internal data class PairingV4DeviceContext(
    val osHardwareUuidB64: String? = null,
    val existingGroupId: String? = null,
    val existingGroupName: String? = null,
    val existingMemberCount: Int = 1,
    val endpoints: List<String> = emptyList(),
)

@Serializable
internal data class GroupProvisionEnvelope(
    val groupId: String,
    val groupName: String,
    val eventsJson: List<String>,
    val wrappedGskJson: String? = null,
    val groupHintKeyB64: String,
    val inviterEndpoints: List<String> = emptyList(),
)

data class PairingV4ServerResponse(
    val httpStatus: Int,
    val bodyJson: String,
)

/**
 * Unified Pairing v4 coordinator (RFC-004 v2.1 §4) driving:
 * - Zero-wait 6-digit PIN + independent 16B `sessionId` + Ed25519-signed `npp4://v4/...` URI + QR + `p4=` mDNS beacon
 * - 60-second background grace window (`enterBackgroundGrace` / `resumeForeground`)
 * - Server-side `/sync/v4/pairing/{info,hello,verify,ack}` with `PairingV4RateLimiter` & `EphemeralTokenStateMachine`
 * - Reinstall / Clone VM detection via `computeMachineHint` (zeroizes `osHardwareUuid` immediately; never logged)
 * - Client-side `joinPeer` verifying signed `npp4://` BEFORE dialing any endpoint, with automatic `/hello` cookie retry
 */
class DefaultPairingV4Coordinator(
    private val crypto: SyncV4CryptoGateway,
    private val syncGroupService: SyncGroupService,
    private val localDeviceNameProvider: () -> String,
    private val localPlatformProvider: () -> String,
    private val localEndpointsProvider: suspend () -> List<String>,
    private val localHardwareUuidProvider: () -> ByteArray? = { null },
    private val bonjourService: PasteBonjourService? = null,
    private val beaconSource: PairingV4BeaconSource? = null,
    private val rateLimiter: PairingV4RateLimiter = PairingV4RateLimiter(),
    private val asciiQrRenderer: (String) -> String = { "" },
    private val isPeerOnline: suspend (deviceId: String) -> Boolean = { deviceId ->
        syncGroupService.status.value
            ?.activeChannels
            ?.containsKey(deviceId) == true
    },
    private val onMergeApproved: (suspend (sessionId: String, winnerGroupId: String) -> Result<Unit>)? = null,
    private val onPairingCompleted: (suspend (peerDeviceId: String, peerEndpoints: List<String>) -> Unit)? = null,
    httpClient: HttpClient? = null,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    private val nowMs: () -> Long = { DateUtils.nowEpochMilliseconds() },
) : PairingV4Coordinator {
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
                connectTimeoutMillis = 2_000L
                socketTimeoutMillis = 70_000L
                requestTimeoutMillis = 70_000L
            }
        }

    private val mutex = Mutex()
    private val _state = MutableStateFlow(PairingV4WorkbenchState())
    override val state: StateFlow<PairingV4WorkbenchState> = _state.asStateFlow()

    private data class ActiveWindowSecrets(
        val sessionIdBytes: ByteArray,
        val sessionIdB64: String,
        val pin: String,
        val ephemeralTokenB64: String,
        val joinMode: String,
        val inviteRole: String,
        val unattended: Boolean,
        val tokenMachineHandle: Long,
        var expiresAtMs: Long,
    )

    private data class AcceptorAttempt(
        val attemptId: String,
        val handle: Long,
        val sessionIdB64: String,
        val bDeviceId: String,
        val authMethod: String,
        val createdAtMs: Long,
        var verifyInFlight: Boolean = false,
        var verified: Boolean = false,
        var peerEndpoints: List<String> = emptyList(),
    )

    private data class ApprovalResolution(
        val approve: Boolean,
        val replaceExistingDeviceId: String? = null,
    )

    private var activeWindow: ActiveWindowSecrets? = null
    private val acceptorAttempts = LinkedHashMap<String, AcceptorAttempt>()
    private val authenticatedMergeSessions = LinkedHashMap<String, AuthenticatedPairingMergeSession>()
    private val claimedMergeSessions = HashSet<String>()
    private var pendingApprovalDeferred: CompletableDeferred<ApprovalResolution>? = null
    private var pendingApprovalSessionId: String? = null
    private var windowExpiryJob: Job? = null
    private var backgroundGraceJob: Job? = null
    private var beaconCollectorJob: Job? = null

    init {
        beaconSource?.let { source ->
            beaconCollectorJob =
                scope.launch {
                    source.activeBeacons.collect { beacons ->
                        _state.update { it.copy(discoveredBeacons = beacons) }
                    }
                }
        }
    }

    override suspend fun openWorkbench(
        role: String,
        unattended: Boolean,
    ): PairingV4WorkbenchState =
        mutex.withLock {
            val normalizedRole = if (role.trim().uppercase() == "MEMBER") "MEMBER" else "ADMIN"
            val group = syncGroupService.ensureInitialized()
            val identity = syncGroupService.getLocalIdentity()
            val members = syncGroupService.getActiveMembers()
            val endpoints = localEndpointsProvider()

            if (rateLimiter.isWindowLocked()) {
                val lockedState =
                    _state.value.copy(
                        windowOpen = false,
                        inBackgroundGrace = false,
                        windowLocked = true,
                        localDeviceId = identity.deviceId,
                        localFingerprint = identity.shortFingerprint(),
                        groupId = group.groupId,
                        groupName = group.groupName,
                        groupMemberCount = members.size,
                        localEndpoints = endpoints,
                        lastErrorCode = PairingV4RateLimiter.CODE_WINDOW_LOCKED,
                        lastErrorMessage = "Pairing window is locked after repeated failures. Unlock to continue.",
                        remainingPinAttempts = 0,
                    )
                _state.value = lockedState
                return@withLock lockedState
            }

            cancelTimersLocked()
            closeActiveSecretsLocked()

            val nextState =
                createFreshWindowLocked(
                    groupId = group.groupId,
                    groupName = group.groupName,
                    memberCount = members.size,
                    identityDeviceId = identity.deviceId,
                    identityFingerprint = identity.shortFingerprint(),
                    signPubB64 = identity.signPublicKeyB64,
                    signSecretB64 = identity.signSecretKeyB64,
                    endpoints = endpoints,
                    role = normalizedRole,
                    unattended = unattended,
                )
            _state.value = nextState
            scheduleWindowExpiryLocked(nextState.expiresAtMs)
            nextState
        }

    override suspend fun enterBackgroundGrace() {
        mutex.withLock {
            val win = activeWindow ?: return@withLock
            if (_state.value.inBackgroundGrace) return@withLock
            val graceEnd = nowMs() + BACKGROUND_GRACE_MS
            backgroundGraceJob?.cancel()
            backgroundGraceJob =
                scope.launch {
                    delay(BACKGROUND_GRACE_MS.milliseconds)
                    closeWorkbench()
                }
            _state.update {
                it.copy(
                    inBackgroundGrace = true,
                    graceEndsAtMs = graceEnd,
                )
            }
            logger.debug {
                "Pairing v4 entered 60s background grace for session=${win.sessionIdB64.take(8)}..."
            }
        }
    }

    override suspend fun resumeForeground() {
        mutex.withLock {
            val win = activeWindow ?: return@withLock
            backgroundGraceJob?.cancel()
            backgroundGraceJob = null
            val now = nowMs()
            val extended = maxOf(win.expiresAtMs, now + ACTIVE_WINDOW_MS)
            win.expiresAtMs = extended
            scheduleWindowExpiryLocked(extended)
            _state.update {
                it.copy(
                    inBackgroundGrace = false,
                    graceEndsAtMs = null,
                    expiresAtMs = extended,
                )
            }
        }
    }

    override suspend fun refreshCode(
        role: String?,
        unattended: Boolean?,
    ): PairingV4WorkbenchState {
        rateLimiter.resetPinFailures()
        val effectiveRole = role ?: _state.value.inviteRole
        val effectiveUnattended = unattended ?: _state.value.unattendedEnabled
        return openWorkbench(role = effectiveRole, unattended = effectiveUnattended)
    }

    override suspend fun unlockWindow(): PairingV4WorkbenchState {
        rateLimiter.unlockAndResetWindow()
        return openWorkbench(
            role = _state.value.inviteRole,
            unattended = _state.value.unattendedEnabled,
        )
    }

    override suspend fun closeWorkbench() {
        mutex.withLock {
            cancelTimersLocked()
            closeActiveSecretsLocked()
            pruneExpiredMergeSessionsLocked(nowMs())
            val mergeIter = authenticatedMergeSessions.entries.iterator()
            while (mergeIter.hasNext()) {
                val entry = mergeIter.next()
                if (entry.value.approvedWinnerGroupId == null && entry.key !in claimedMergeSessions) {
                    entry.value.zeroize()
                    mergeIter.remove()
                }
            }
            bonjourService?.setPairingV4Beacon(null)
            pendingApprovalDeferred?.complete(ApprovalResolution(approve = false))
            pendingApprovalDeferred = null
            pendingApprovalSessionId = null
            _state.update {
                val retainedPendingMerge =
                    it.pendingMerge?.takeIf { pending ->
                        authenticatedMergeSessions.containsKey(pending.sessionId)
                    }
                it.copy(
                    windowOpen = false,
                    inBackgroundGrace = false,
                    sessionId = null,
                    pin = null,
                    inviteUri = null,
                    asciiQr = null,
                    expiresAtMs = 0L,
                    graceEndsAtMs = null,
                    pendingApproval = null,
                    pendingMerge = retainedPendingMerge,
                )
            }
        }
    }

    override suspend fun resolvePendingApproval(
        sessionId: String,
        approve: Boolean,
        replaceExistingDeviceId: String?,
    ): Result<Unit> =
        runCatching {
            mutex.withLock {
                val deferred =
                    pendingApprovalDeferred
                        ?: error("No pending Pairing v4 approval request")
                if (pendingApprovalSessionId != null &&
                    sessionId.isNotBlank() &&
                    pendingApprovalSessionId != sessionId
                ) {
                    error("Pending approval sessionId mismatch")
                }
                deferred.complete(
                    ApprovalResolution(
                        approve = approve,
                        replaceExistingDeviceId = replaceExistingDeviceId,
                    ),
                )
                pendingApprovalDeferred = null
                pendingApprovalSessionId = null
                _state.update { it.copy(pendingApproval = null) }
            }
        }

    override suspend fun resolvePendingMerge(
        sessionId: String,
        winnerGroupId: String,
    ): Result<Unit> =
        runCatching {
            val trimmedWinner = winnerGroupId.trim()
            require(trimmedWinner.isNotEmpty()) { "winnerGroupId must not be blank" }
            val hasAuthenticatedSession =
                mutex.withLock {
                    pruneExpiredMergeSessionsLocked(nowMs())
                    val existing = authenticatedMergeSessions[sessionId]
                    if (existing != null) {
                        require(trimmedWinner == existing.localGroupId || trimmedWinner == existing.remoteGroupId) {
                            "winnerGroupId=$trimmedWinner does not match either merging group"
                        }
                        authenticatedMergeSessions[sessionId] = existing.copyWithApproval(trimmedWinner)
                        existing.zeroize()
                        true
                    } else {
                        false
                    }
                }
            val hasReachablePeerEndpoint =
                _state.value.pendingMerge
                    ?.takeIf { it.sessionId == sessionId }
                    ?.peerEndpoints
                    ?.any { it.isNotBlank() } == true
            val callback = onMergeApproved
            if (callback != null && (!hasAuthenticatedSession || hasReachablePeerEndpoint)) {
                val outcome = callback(sessionId, trimmedWinner)
                if (outcome.isFailure) {
                    val errMsg = outcome.exceptionOrNull()?.message.orEmpty()
                    if (hasAuthenticatedSession && errMsg.contains(CODE_MERGE_AWAITING_PEER_APPROVAL)) {
                        // Local admin explicitly approved; keep authenticated session active until peer approves.
                        return@runCatching
                    }
                    throw outcome.exceptionOrNull()!!
                }
            }
            if (!hasAuthenticatedSession) {
                _state.update { it.copy(pendingMerge = null) }
            }
        }

    suspend fun getAuthenticatedMergeSession(sessionId: String): AuthenticatedPairingMergeSession? =
        mutex.withLock {
            pruneExpiredMergeSessionsLocked(nowMs())
            authenticatedMergeSessions[sessionId]?.let { s ->
                s.copy(aeadKeyBytes = s.aeadKeyBytes.copyOf())
            }
        }

    suspend fun tryClaimMergeSessionForCommit(sessionId: String): AuthenticatedPairingMergeSession? =
        mutex.withLock {
            pruneExpiredMergeSessionsLocked(nowMs())
            if (sessionId in claimedMergeSessions) return@withLock null
            val existing = authenticatedMergeSessions[sessionId] ?: return@withLock null
            if (existing.approvedWinnerGroupId == null) return@withLock null
            claimedMergeSessions.add(sessionId)
            existing.copy(aeadKeyBytes = existing.aeadKeyBytes.copyOf())
        }

    suspend fun releaseMergeSessionCommitClaim(sessionId: String) {
        mutex.withLock {
            claimedMergeSessions.remove(sessionId)
        }
    }

    suspend fun consumeAuthenticatedMergeSession(sessionId: String) {
        mutex.withLock {
            claimedMergeSessions.remove(sessionId)
            authenticatedMergeSessions.remove(sessionId)?.zeroize()
            if (_state.value.pendingMerge?.sessionId == sessionId) {
                _state.update { it.copy(pendingMerge = null) }
            }
        }
    }

    // =========================================================================
    // Server-side `/sync/v4/pairing/{info,hello,verify,ack}` handlers
    // =========================================================================

    suspend fun handleInfo(): PairingV4ServerResponse =
        mutex.withLock {
            if (rateLimiter.isWindowLocked()) {
                return@withLock errorResponse(
                    423,
                    PairingV4RateLimiter.CODE_WINDOW_LOCKED,
                    "Pairing window is locked",
                )
            }
            val win =
                activeWindow
                    ?: return@withLock errorResponse(404, "PAIRING_WINDOW_CLOSED", "Pairing window is not open")
            if (nowMs() > win.expiresAtMs) {
                return@withLock errorResponse(410, "PAIRING_WINDOW_EXPIRED", "Pairing window expired")
            }
            val group = syncGroupService.getActiveGroup()
            val identity = syncGroupService.getLocalIdentity()
            val activeMembers = syncGroupService.getActiveMembers()
            val headHashes =
                runCatching { json.decodeFromString<List<String>>(group.headHashesJson) }.getOrDefault(emptyList())
            val info =
                PairingV4InfoResponse(
                    sessionIdB64 = win.sessionIdB64,
                    aDeviceId = identity.deviceId,
                    aDeviceName = localDeviceNameProvider().ifBlank { "NemessixPaste Device" },
                    aSignPubB64 = identity.signPublicKeyB64,
                    aKxPubB64 = identity.kxPublicKeyB64,
                    aGroupId = group.groupId,
                    aGroupName = group.groupName,
                    aMemberCount = activeMembers.size,
                    aRosterHeadHashes = headHashes,
                    joinMode = win.joinMode,
                    expiresAtMs = win.expiresAtMs,
                )
            PairingV4ServerResponse(200, json.encodeToString(info))
        }

    suspend fun handleHello(
        sourceIp: String,
        request: PairingV4HelloRequest,
    ): PairingV4ServerResponse {
        val activeCount =
            mutex.withLock {
                pruneStaleAttemptsLocked(nowMs())
                acceptorAttempts.size
            }
        when (
            val decision =
                rateLimiter.checkHello(
                    sourceIp = sourceIp,
                    sessionId = request.sessionIdB64,
                    providedCookie = request.helloCookie,
                    activeSessionCount = activeCount,
                )
        ) {
            is PairingV4RateLimiter.HelloDecision.CookieChallenge -> {
                return PairingV4ServerResponse(
                    httpStatus = 429,
                    bodyJson =
                        json.encodeToString(
                            PairingV4ErrorBody(
                                errorCode = CODE_COOKIE_REQUIRED,
                                message = "Stateless /hello cookie challenge required",
                                helloCookie = decision.cookie,
                            ),
                        ),
                )
            }
            is PairingV4RateLimiter.HelloDecision.Rejected -> {
                return errorResponse(
                    decision.httpStatus,
                    decision.errorCode,
                    "Pairing /hello rejected (${decision.errorCode})",
                    retryAfterMs = decision.retryAfterMs.takeIf { it > 0L },
                )
            }
            PairingV4RateLimiter.HelloDecision.Allowed -> Unit
        }

        return mutex.withLock {
            val win =
                activeWindow
                    ?: return@withLock errorResponse(404, "PAIRING_WINDOW_CLOSED", "Pairing window is not open")
            val now = nowMs()
            if (now > win.expiresAtMs) {
                return@withLock errorResponse(410, "PAIRING_WINDOW_EXPIRED", "Pairing window expired")
            }
            if (request.sessionIdB64 != win.sessionIdB64) {
                return@withLock errorResponse(404, "PAIRING_SESSION_MISMATCH", "Unknown pairing sessionId")
            }
            pruneStaleAttemptsLocked(now)
            if (acceptorAttempts.size >= MAX_ACTIVE_ATTEMPTS) {
                return@withLock errorResponse(
                    429,
                    CODE_ATTEMPTS_EXHAUSTED,
                    "Too many concurrent pairing attempts",
                )
            }

            val authMethod = if (request.authMethod.uppercase() == "TOKEN") "TOKEN" else "PIN"
            if (authMethod == "TOKEN") {
                val stateCheck =
                    crypto
                        .tokenMachineOp(
                            buildJsonObject {
                                put("handle", win.tokenMachineHandle)
                                put("op", "stateAt")
                                put("nowMs", now)
                            }.toString(),
                        ).getOrElse {
                            return@withLock errorResponse(500, "PAIRING_TOKEN_ERROR", it.message ?: "Token state error")
                        }
                when (stateCheck["state"]?.jsonPrimitive?.content) {
                    "PENDING_APPROVAL" ->
                        return@withLock errorResponse(429, "PAIRING_APPROVAL_BUSY", "Approval already in progress")
                    "CONSUMED" ->
                        return@withLock errorResponse(410, "PAIRING_INVITE_CONSUMED", "Invite token already consumed")
                }
            }

            val group = syncGroupService.getActiveGroup()
            val identity = syncGroupService.getLocalIdentity()
            val headHashes =
                runCatching { json.decodeFromString<List<String>>(group.headHashesJson) }.getOrDefault(emptyList())

            val startJson =
                buildJsonObject {
                    put("sessionIdB64", win.sessionIdB64)
                    put("aDeviceId", identity.deviceId)
                    put("bDeviceId", request.bDeviceId)
                    put("pAB64", request.pAB64)
                    if (authMethod == "TOKEN") {
                        put("ephemeralJoinTokenB64", win.ephemeralTokenB64)
                    } else {
                        put("pin", win.pin)
                    }
                    put("aSignSecretB64", identity.signSecretKeyB64)
                    put("aKxPubB64", identity.kxPublicKeyB64)
                    put("aGroupId", group.groupId)
                    put("nonceBB64", request.nonceBB64)
                    put("bSignPubB64", request.bSignPubB64)
                    put("bKxPubB64", request.bKxPubB64)
                    put("aRosterHeadHashes", buildJsonArray { headHashes.forEach { add(it) } })
                    put("expiresAtMs", win.expiresAtMs)
                }.toString()

            val acc =
                crypto.spake2AcceptorStart(startJson).getOrElse { err ->
                    return@withLock errorResponse(400, "PAIRING_HELLO_INVALID", err.message ?: "SPAKE2 start failed")
                }
            val handle = acc["handle"]!!.jsonPrimitive.long
            val attemptId = L1HttpCryptoHelper.bytesToHex(CryptographyRandom.nextBytes(16))
            pruneStaleAttemptsLocked(now)
            if (acceptorAttempts.size >= MAX_ACTIVE_ATTEMPTS) {
                crypto.handleClose(handle)
                return@withLock errorResponse(
                    429,
                    CODE_ATTEMPTS_EXHAUSTED,
                    "Too many concurrent pairing attempts",
                )
            }
            acceptorAttempts[attemptId] =
                AcceptorAttempt(
                    attemptId = attemptId,
                    handle = handle,
                    sessionIdB64 = win.sessionIdB64,
                    bDeviceId = request.bDeviceId,
                    authMethod = authMethod,
                    createdAtMs = now,
                )

            val resp =
                PairingV4HelloResponse(
                    attemptId = attemptId,
                    aDeviceId = identity.deviceId,
                    aDeviceName = localDeviceNameProvider().ifBlank { "NemessixPaste Device" },
                    aSignPubB64 = identity.signPublicKeyB64,
                    aKxPubB64 = identity.kxPublicKeyB64,
                    aGroupId = group.groupId,
                    aGroupName = group.groupName,
                    aRosterHeadHashes = headHashes,
                    pBB64 = acc["pBB64"]!!.jsonPrimitive.content,
                    nonceAB64 = acc["nonceAB64"]!!.jsonPrimitive.content,
                    aSigB64 = acc["aSigB64"]!!.jsonPrimitive.content,
                    expiresAtMs = win.expiresAtMs,
                )
            PairingV4ServerResponse(200, json.encodeToString(resp))
        }
    }

    suspend fun handleVerify(
        sourceIp: String,
        request: PairingV4VerifyRequest,
    ): PairingV4ServerResponse {
        when (val check = rateLimiter.checkVerifyAllowed(sourceIp, request.bDeviceId)) {
            is PairingV4RateLimiter.VerifyCheckDecision.Rejected -> {
                return errorResponse(
                    check.httpStatus,
                    check.errorCode,
                    "Pairing /verify blocked (${check.errorCode})",
                    retryAfterMs = check.retryAfterMs.takeIf { it > 0L },
                    remainingPinAttempts = check.remainingPinAttempts,
                )
            }
            PairingV4RateLimiter.VerifyCheckDecision.Allowed -> Unit
        }

        val group = syncGroupService.getActiveGroup()
        val identity = syncGroupService.getLocalIdentity()
        val now = nowMs()

        val claimOutcome =
            mutex.withLock {
                val win = activeWindow
                if (win == null) {
                    return@withLock errorResponse(404, "PAIRING_WINDOW_CLOSED", "Pairing window is not open")
                }
                val att = acceptorAttempts[request.attemptId]
                if (att == null ||
                    att.sessionIdB64 != request.sessionIdB64 ||
                    att.bDeviceId != request.bDeviceId
                ) {
                    return@withLock errorResponse(404, "PAIRING_SESSION_NOT_FOUND", "Unknown pairing attempt")
                }
                if (att.verifyInFlight || att.verified) {
                    return@withLock errorResponse(
                        409,
                        "PAIRING_VERIFY_ALREADY_CLAIMED",
                        "Pairing attempt is already being verified or completed",
                    )
                }
                att.verifyInFlight = true
                Pair(att, win)
            }
        if (claimOutcome is PairingV4ServerResponse) {
            return claimOutcome
        }
        @Suppress("UNCHECKED_CAST")
            val (attempt, winSnapshot) = claimOutcome as Pair<AcceptorAttempt, ActiveWindowSecrets>
        val isToken = attempt.authMethod == "TOKEN"
        val isTokenConfirmMode = isToken && winSnapshot.joinMode == "ONE_TIME_TOKEN_CONFIRM"
        val claimantId = request.attemptId
        var reservedApproval = false
        var ownedPrompt: CompletableDeferred<ApprovalResolution>? = null

        fun tokenOp(
            op: String,
            timestamp: Long = nowMs(),
        ): JsonObject =
            crypto
                .tokenMachineOp(
                    buildJsonObject {
                        put("handle", winSnapshot.tokenMachineHandle)
                        put("op", op)
                        put("nowMs", timestamp)
                        if (isTokenConfirmMode) put("claimantId", claimantId)
                    }.toString(),
                ).getOrThrow()

        var keepAttemptForAck = false
        try {
            val verifyResult =
                crypto.spake2AcceptorVerify(
                    buildJsonObject {
                        put("handle", attempt.handle)
                        put("confirmBB64", request.confirmBB64)
                        put("joinIntent", request.joinIntent)
                        put("deviceContextCiphertextB64", request.deviceContextCiphertextB64)
                        put("expectedGroupId", group.groupId)
                        put("expectedInviterDeviceId", identity.deviceId)
                        put("expectedInviterSignPubB64", identity.signPublicKeyB64)
                        put("nowMs", now)
                    }.toString(),
                )

            if (verifyResult.isFailure) {
                val outcome = rateLimiter.recordVerifyFailure(sourceIp, request.bDeviceId)
                if (outcome.windowLocked) {
                    closeWorkbench()
                    _state.update {
                        it.copy(
                            windowLocked = true,
                            remainingPinAttempts = 0,
                            lastErrorCode = PairingV4RateLimiter.CODE_WINDOW_LOCKED,
                            lastErrorMessage = "Pairing window locked after repeated verification failures.",
                        )
                    }
                    return errorResponse(
                        423,
                        PairingV4RateLimiter.CODE_WINDOW_LOCKED,
                        "Pairing window locked after repeated failures",
                        retryAfterMs = outcome.sourceRetryAfterMs,
                        remainingPinAttempts = 0,
                    )
                }
                if (outcome.pinRotated) {
                    rotatePinInPlace()
                    return errorResponse(
                        401,
                        PairingV4RateLimiter.CODE_PIN_ROTATED,
                        "PIN verification failed 3 times; PIN has been rotated",
                        retryAfterMs = outcome.sourceRetryAfterMs,
                        remainingPinAttempts = PairingV4RateLimiter.MAX_FAILURES_PER_PIN,
                    )
                }
                _state.update {
                    it.copy(
                        remainingPinAttempts = outcome.remainingPinAttempts,
                        lastErrorCode = "PAIRING_VERIFY_FAILED",
                        lastErrorMessage = "Pairing code verification failed",
                    )
                }
                return errorResponse(
                    401,
                    "PAIRING_VERIFY_FAILED",
                    "SPAKE2 confirmation or JoinIntent verification failed",
                    retryAfterMs = outcome.sourceRetryAfterMs,
                    remainingPinAttempts = outcome.remainingPinAttempts,
                )
            }

            rateLimiter.recordVerifySuccess(sourceIp, request.bDeviceId)
            val verifyObj = verifyResult.getOrThrow()
            val spakeTranscriptHashB64 = verifyObj["spakeTranscriptHashB64"]!!.jsonPrimitive.content
            if (syncGroupService.isDeviceRevoked(request.bDeviceId)) {
                return errorResponse(
                    409,
                    CODE_DEVICE_REVOKED,
                    "This device identity was previously revoked. Rotate identity and retry.",
                    revocationSignatureB64 =
                        crypto
                            .ed25519Sign(
                                identity.signSecretKeyB64,
                                revocationMessageB64(spakeTranscriptHashB64, request.bDeviceId),
                            ).getOrThrow(),
                )
            }

            // Extract decrypted deviceContext — compute machineHint immediately & NEVER log/persist raw osHardwareUuid!
            val decryptedCtxB64 = verifyObj["deviceContextPlaintextB64"]!!.jsonPrimitive.content
            val deviceCtx =
                runCatching {
                    json.decodeFromString<PairingV4DeviceContext>(codecs.base64Decode(decryptedCtxB64).decodeToString())
                }.getOrDefault(PairingV4DeviceContext())

            val activeMembers = syncGroupService.getActiveMembers()
            // M1B-G-02 & R2-P0-01: Never overwrite an independent multi-device group; bind authenticated
            // SPAKE2-derived AEAD merge session and require explicit dual-admin confirmation!
            if (!deviceCtx.existingGroupId.isNullOrBlank() &&
                deviceCtx.existingGroupId != group.groupId &&
                deviceCtx.existingMemberCount > 1 &&
                activeMembers.size > 1
            ) {
                val peerSignPubBytes =
                    request.joinIntent.jsonObject["targetSignPub"]
                        ?.jsonArray
                        ?.map { it.jsonPrimitive.intOrNull?.toByte() ?: 0 }
                        ?.toByteArray()
                        ?: ByteArray(0)
                val peerSignPubB64 = codecs.base64Encode(peerSignPubBytes)
                val transcriptBytes = codecs.base64Decode(spakeTranscriptHashB64)
                val aeadKeyBytes =
                    try {
                        derivePairingMergeAeadKey(
                            spakeTranscriptHashBytes = transcriptBytes,
                            sessionId = request.sessionIdB64,
                            deviceIdA = identity.deviceId,
                            deviceIdB = request.bDeviceId,
                            groupIdA = group.groupId,
                            groupIdB = deviceCtx.existingGroupId,
                        )
                    } finally {
                        transcriptBytes.fill(0)
                    }
                val now = nowMs()
                mutex.withLock {
                    pruneExpiredMergeSessionsLocked(now)
                    authenticatedMergeSessions.remove(request.sessionIdB64)?.zeroize()
                    authenticatedMergeSessions[request.sessionIdB64] =
                        AuthenticatedPairingMergeSession(
                            sessionId = request.sessionIdB64,
                            aeadKeyBytes = aeadKeyBytes,
                            localGroupId = group.groupId,
                            remoteGroupId = deviceCtx.existingGroupId,
                            peerDeviceId = request.bDeviceId,
                            peerSignPubB64 = peerSignPubB64,
                            peerEndpoints = deviceCtx.endpoints,
                            expiresAtMs = now + MERGE_SESSION_TTL_MS,
                            approvedWinnerGroupId = null,
                        )
                }
                _state.update {
                    it.copy(
                        pendingMerge =
                            PairingV4PendingMergePrompt(
                                sessionId = request.sessionIdB64,
                                localGroupId = group.groupId,
                                localGroupName = group.groupName,
                                localMemberCount = activeMembers.size,
                                remoteGroupId = deviceCtx.existingGroupId,
                                remoteGroupName =
                                    deviceCtx.existingGroupName?.takeIf { name -> name.isNotBlank() }
                                        ?: deviceCtx.existingGroupId,
                                remoteMemberCount = deviceCtx.existingMemberCount,
                                peerDeviceId = request.bDeviceId,
                                peerEndpoints = deviceCtx.endpoints,
                            ),
                    )
                }
                return errorResponse(
                    409,
                    CODE_GROUP_MERGE_REQUIRED,
                    "Independent multi-device SyncGroups require explicit dual-admin GROUP_MERGE",
                )
            }

            val computedHint: String? =
                deviceCtx.osHardwareUuidB64?.takeIf { it.isNotBlank() }?.let { hwUuidB64 ->
                    val hintKeyB64 = syncGroupService.getGroupHintKeyB64()
                    crypto.computeMachineHint(hintKeyB64, hwUuidB64).getOrNull()
                }

            val matchedExisting =
                computedHint?.let { hint ->
                    activeMembers.firstOrNull { m ->
                        m.deviceId != identity.deviceId && m.machineHint == hint
                    }
                }
            val matchedOnline =
                if (matchedExisting != null) {
                    runCatching { isPeerOnline(matchedExisting.deviceId) }.getOrDefault(false)
                } else {
                    false
                }

            val jiObj = request.joinIntent.jsonObject
            val candidateName = jiObj["displayName"]?.jsonPrimitive?.content ?: request.bDeviceId
            val candidatePlatform = jiObj["platform"]?.jsonPrimitive?.content ?: "Unknown"
            val requestedRole = jiObj["requestedRole"]?.jsonPrimitive?.content ?: "ADMIN"

            // Enforce EphemeralTokenStateMachine & interactive confirmation when required.
            var effectiveReplaceDeviceId: String? =
                if (matchedExisting != null && !matchedOnline) matchedExisting.deviceId else null
            if (isTokenConfirmMode || matchedExisting != null) {
                val approvalCreatedAt = nowMs()
                val approvalDeferred = CompletableDeferred<ApprovalResolution>()
                mutex.withLock {
                    if (activeWindow !== winSnapshot || approvalCreatedAt > winSnapshot.expiresAtMs) {
                        return errorResponse(410, "PAIRING_WINDOW_EXPIRED", "Pairing window expired")
                    }
                    if (pendingApprovalDeferred != null) {
                        return errorResponse(429, "PAIRING_APPROVAL_BUSY", "Another approval prompt is active")
                    }
                    if (isTokenConfirmMode) {
                        val beginResp = tokenOp("beginApproval")
                        if (beginResp["ok"]?.jsonPrimitive?.booleanOrNull != true) {
                            val status = beginResp["httpStatus"]?.jsonPrimitive?.intOrNull ?: 429
                            val code = beginResp["errorCode"]?.jsonPrimitive?.content ?: "PAIRING_APPROVAL_BUSY"
                            return errorResponse(status, code, "Pairing approval unavailable ($code)")
                        }
                        reservedApproval = true
                    }
                    ownedPrompt = approvalDeferred
                    pendingApprovalDeferred = approvalDeferred
                    pendingApprovalSessionId = request.sessionIdB64
                    _state.update {
                        it.copy(
                            pendingApproval =
                                PairingV4PendingApproval(
                                    sessionId = request.sessionIdB64,
                                    candidateDeviceId = request.bDeviceId,
                                    candidateDeviceName = candidateName,
                                    candidatePlatform = candidatePlatform,
                                    candidateFingerprint =
                                        request.bDeviceId
                                            .removePrefix("npd_")
                                            .take(8)
                                            .chunked(4)
                                            .joinToString(" "),
                                    requestedRole = requestedRole,
                                    matchedExistingDeviceId = matchedExisting?.deviceId,
                                    matchedExistingDeviceName = matchedExisting?.effectiveDisplayName(),
                                    matchedExistingOnline = matchedOnline,
                                    createdAtMs = approvalCreatedAt,
                                    deadlineMs = approvalCreatedAt + APPROVAL_TIMEOUT_MS,
                                ),
                        )
                    }
                }

                val resolution =
                    withTimeoutOrNull(APPROVAL_TIMEOUT_MS.milliseconds) {
                        approvalDeferred.await()
                    }
                if (resolution == null || !resolution.approve) {
                    // An explicit rejection revokes the invite. A timeout only releases the reservation.
                    if (resolution != null && isToken) {
                        mutex.withLock {
                            if (activeWindow === winSnapshot) tokenOp("rejectOrRevoke")
                            reservedApproval = false
                        }
                    }
                    val code = if (resolution == null) "PAIRING_APPROVAL_TIMEOUT" else "PAIRING_REJECTED"
                    val status = if (resolution == null) 408 else 403
                    return errorResponse(status, code, "Pairing request was not approved ($code)")
                }

                effectiveReplaceDeviceId =
                    resolution.replaceExistingDeviceId
                        ?: if (matchedExisting != null && !matchedOnline) matchedExisting.deviceId else null
            }

            // Clone VM rule: if matched existing device is ONLINE and user adds as separate device, drop machineHint!
            val effectiveMachineHint =
                if (matchedExisting != null && matchedOnline && effectiveReplaceDeviceId == null) {
                    null
                } else {
                    computedHint
                }

            // Serialize the final eligibility check, durable roster update and token delivery.
            // No lock is held while waiting for a user to approve the prompt.
            val updatedGroup =
                mutex.withLock {
                    val commitAt = nowMs()
                    if (activeWindow !== winSnapshot ||
                        commitAt > winSnapshot.expiresAtMs ||
                        acceptorAttempts[request.attemptId] !== attempt
                    ) {
                        return errorResponse(410, "PAIRING_WINDOW_EXPIRED", "Pairing window expired")
                    }
                    if (isToken) {
                        val token = tokenOp("stateAt", commitAt)
                        val state = token["state"]?.jsonPrimitive?.content
                        if (state == "CONSUMED") {
                            return errorResponse(410, "PAIRING_INVITE_CONSUMED", "Invite token already consumed")
                        }
                        if (isTokenConfirmMode) {
                            if (state != "PENDING_APPROVAL" ||
                                token["claimantId"]?.jsonPrimitive?.content != claimantId
                            ) {
                                return errorResponse(408, "PAIRING_APPROVAL_TIMEOUT", "Pairing approval expired")
                            }
                        } else if (state != "ACTIVE") {
                            return errorResponse(429, "PAIRING_APPROVAL_BUSY", "Invite is unavailable")
                        }
                    }
                    val committed =
                        withContext(NonCancellable) {
                            syncGroupService.addOrReplaceMember(
                                joinIntentJson = request.joinIntent.toString(),
                                computedMachineHint = effectiveMachineHint,
                                replaceDeviceId = effectiveReplaceDeviceId,
                            )
                        }.getOrElse { err ->
                            logger.warn(err) { "Failed to add/replace member ${request.bDeviceId} during Pairing v4" }
                            return errorResponse(
                                400,
                                "PAIRING_ROSTER_COMMIT_FAILED",
                                err.message ?: "Roster commit failed",
                            )
                        }
                    if (isToken) {
                        // Use the validated instant so expiry during database I/O cannot split the commit.
                        val consumed =
                            tokenOp(if (isTokenConfirmMode) "approveAndConsume" else "consumeUnattended", commitAt)
                        if (consumed["ok"]?.jsonPrimitive?.booleanOrNull != true) {
                            return errorResponse(500, "PAIRING_TOKEN_ERROR", "Failed to finalize invite token")
                        }
                        reservedApproval = false
                    }
                    committed
                }

            val allEvents = syncGroupService.getAllRosterEventsJson()
            val hintKeyB64 = syncGroupService.getGroupHintKeyB64()
            val inviterEndpoints = localEndpointsProvider()
            val wrappedGskForJoiner =
                extractLatestWrappedGskForDevice(updatedGroup.compiledRosterJson, request.bDeviceId)

            val provisionEnv =
                GroupProvisionEnvelope(
                    groupId = updatedGroup.groupId,
                    groupName = updatedGroup.groupName,
                    eventsJson = allEvents,
                    wrappedGskJson = wrappedGskForJoiner,
                    groupHintKeyB64 = hintKeyB64,
                    inviterEndpoints = inviterEndpoints,
                )
            val provisionPlainB64 = codecs.base64Encode(json.encodeToString(provisionEnv).encodeToByteArray())

            val sealed =
                crypto
                    .spake2AcceptorSealProvision(
                        buildJsonObject {
                            put("handle", attempt.handle)
                            put("provisionPlaintextB64", provisionPlainB64)
                        }.toString(),
                    ).getOrElse { err ->
                        return errorResponse(
                            500,
                            "PAIRING_PROVISION_SEAL_FAILED",
                            err.message ?: "Seal provision failed",
                        )
                    }

            mutex.withLock {
                attempt.verified = true
                attempt.verifyInFlight = false
                attempt.peerEndpoints = deviceCtx.endpoints
            }
            keepAttemptForAck = true
            _state.update {
                it.copy(
                    lastPairedPeerName = candidateName,
                    groupMemberCount = syncGroupService.getActiveMembers().size,
                    lastErrorCode = null,
                    lastErrorMessage = null,
                )
            }

            val resp =
                PairingV4VerifyResponse(
                    confirmAB64 = sealed["confirmAB64"]!!.jsonPrimitive.content,
                    provisionCiphertextB64 = sealed["provisionCiphertextB64"]!!.jsonPrimitive.content,
                )
            return PairingV4ServerResponse(200, json.encodeToString(resp))
        } finally {
            withContext(NonCancellable) {
                mutex.withLock {
                    if (ownedPrompt != null && pendingApprovalDeferred === ownedPrompt) {
                        pendingApprovalDeferred = null
                        pendingApprovalSessionId = null
                        _state.update { it.copy(pendingApproval = null) }
                    }
                    if (reservedApproval && activeWindow === winSnapshot) {
                        runCatching { tokenOp("cancelApproval") }
                            .onFailure { logger.warn(it) { "Failed to release pending pairing approval" } }
                    }
                    if (!keepAttemptForAck && acceptorAttempts[request.attemptId] === attempt) {
                        acceptorAttempts.remove(request.attemptId)
                        crypto.handleClose(attempt.handle)
                    }
                }
            }
        }
    }

    suspend fun handleAck(request: PairingV4AckRequest): PairingV4ServerResponse {
        val attempt =
            mutex.withLock {
                acceptorAttempts.remove(request.attemptId)
            } ?: return errorResponse(404, "PAIRING_SESSION_NOT_FOUND", "Unknown pairing attempt for /ack")

        try {
            if (!attempt.verified) {
                return errorResponse(400, "PAIRING_NOT_VERIFIED", "Pairing attempt has not been verified")
            }
            if (attempt.sessionIdB64 != request.sessionIdB64) {
                return errorResponse(400, "PAIRING_SESSION_MISMATCH", "Session mismatch in /ack")
            }

            val verified =
                crypto.spake2AcceptorVerifyAck(
                    buildJsonObject {
                        put("handle", attempt.handle)
                        put("receiptMacB64", request.receiptMacB64)
                    }.toString(),
                )
            if (verified.isFailure) {
                return errorResponse(401, "PAIRING_ACK_INVALID", "Commit receipt MAC verification failed")
            }

            _state.update { it.copy(pendingApproval = null) }
            syncGroupService.refreshStatusSnapshot()
            runCatching { onPairingCompleted?.invoke(attempt.bDeviceId, attempt.peerEndpoints) }
                .onFailure { logger.warn(it) { "onPairingCompleted callback failed for ${attempt.bDeviceId}" } }
            return PairingV4ServerResponse(200, json.encodeToString(PairingV4AckResponse(verified = true)))
        } finally {
            crypto.handleClose(attempt.handle)
        }
    }

    // =========================================================================
    // Client-side `joinPeer` (PIN or signed `npp4://v4/...` URI)
    // =========================================================================

    override suspend fun joinPeer(
        pin: String?,
        inviteUri: String?,
        targetEndpoint: String?,
        requestedRole: String,
    ): PairingV4JoinOutcome {
        val normalizedRole = if (requestedRole.trim().uppercase() == "MEMBER") "MEMBER" else "ADMIN"
        val trimmedInvite = inviteUri?.trim()?.takeIf { it.isNotEmpty() }
        val trimmedPin = pin?.trim()?.takeIf { it.isNotEmpty() }
        var localIdentity = syncGroupService.getLocalIdentity()
        var alreadyRotatedForRetry = false

        _state.update { it.copy(isSubmitting = true, lastErrorCode = null, lastErrorMessage = null) }
        try {
            // 1. If inviteUri is provided, verify Ed25519 signature & expiry BEFORE dialing ANY endpoint!
            var decodedInviteSessionIdB64: String? = null
            var decodedInviterDeviceId: String? = null
            var decodedInviterSignPubB64: String? = null
            var decodedEndpoints: List<String> = emptyList()
            var useTokenAuth = false

            if (trimmedInvite != null) {
                val decoded =
                    crypto.decodeVerifyInvite(trimmedInvite, nowMs()).getOrElse { err ->
                        val safeMsg = redactForLog(err.message ?: "Invalid or expired npp4:// invite URI")
                        logger.warn { "Rejected invite URI before dialing: $safeMsg" }
                        return failJoinOutcome("PAIRING_INVITE_INVALID", safeMsg, localIdentity.deviceId)
                    }
                decodedInviteSessionIdB64 = decoded["sessionIdB64"]!!.jsonPrimitive.content
                decodedInviterDeviceId = decoded["inviterDeviceId"]!!.jsonPrimitive.content
                decodedInviterSignPubB64 = decoded["inviterSignPubB64"]!!.jsonPrimitive.content
                decodedEndpoints = decoded["endpoints"]?.jsonArray?.map { it.jsonPrimitive.content }.orEmpty()
                useTokenAuth = decoded["hasEphemeralToken"]?.jsonPrimitive?.booleanOrNull == true
                if (!useTokenAuth && trimmedPin == null) {
                    return failJoinOutcome(
                        "PAIRING_PIN_REQUIRED",
                        "Invite requires a 6-digit PIN",
                        localIdentity.deviceId,
                    )
                }
            } else if (trimmedPin == null) {
                return failJoinOutcome(
                    "PAIRING_SECRET_REQUIRED",
                    "Provide either a 6-digit PIN or a signed npp4:// invite URI",
                    localIdentity.deviceId,
                )
            }

            // 2. Resolve candidate endpoints (explicit target > invite endpoints > mDNS beacon auto-lock).
            val candidateEndpoints =
                buildList {
                    targetEndpoint?.trim()?.takeIf { it.isNotEmpty() }?.let { add(it) }
                    if (isEmpty() && decodedEndpoints.isNotEmpty()) {
                        addAll(decodedEndpoints)
                    }
                    if (isEmpty()) {
                        val beacons = _state.value.discoveredBeacons
                        beacons.forEach { b -> addAll(b.endpoints) }
                    }
                }.distinct()

            if (candidateEndpoints.isEmpty()) {
                return failJoinOutcome(
                    "PAIRING_NO_TARGET_ENDPOINT",
                    "No pairing peer discovered nearby; enter IP:Port or paste a signed invite link",
                    localIdentity.deviceId,
                )
            }

            var lastErrorCode = "PAIRING_CONNECT_FAILED"
            var lastErrorMessage = "Failed to reach pairing peer"

            for (ep in candidateEndpoints) {
                suspend fun attemptJoin() =
                    runJoinAttemptAgainstEndpoint(
                        endpoint = ep,
                        localIdentity = localIdentity,
                        pin = trimmedPin,
                        inviteUri = if (useTokenAuth) trimmedInvite else null,
                        expectedSessionIdB64 = decodedInviteSessionIdB64,
                        expectedInviterDeviceId = decodedInviterDeviceId,
                        expectedInviterSignPubB64 = decodedInviterSignPubB64,
                        requestedRole = normalizedRole,
                    )
                var outcome = attemptJoin()
                // Only /verify can report a revoked identity after the signed HelloAck check.
                if (!alreadyRotatedForRetry &&
                    outcome.errorCode == CODE_DEVICE_REVOKED &&
                    outcome.peerDeviceId != null
                ) {
                    if (syncGroupService.getLocalIdentity().deviceId == localIdentity.deviceId) {
                        syncGroupService.resetMembershipAndRotateIdentity("REJOIN_AFTER_REVOCATION").getOrElse { err ->
                            return failJoinOutcome(
                                "PAIRING_IDENTITY_ROTATION_FAILED",
                                err.message ?: "Could not rotate revoked identity",
                                localIdentity.deviceId,
                            )
                        }
                    }
                    alreadyRotatedForRetry = true
                    localIdentity = syncGroupService.getLocalIdentity()
                    outcome = attemptJoin()
                }
                if (outcome.paired) {
                    _state.update {
                        it.copy(
                            lastPairedPeerName = outcome.peerDeviceName,
                            lastErrorCode = null,
                            lastErrorMessage = null,
                        )
                    }
                    return outcome
                }
                if (outcome.requiresMergeConfirmation) {
                    _state.update {
                        it.copy(
                            lastErrorCode = outcome.errorCode,
                            lastErrorMessage = redactForLog(outcome.message),
                        )
                    }
                    return outcome
                }
                lastErrorCode = outcome.errorCode ?: lastErrorCode
                lastErrorMessage = redactForLog(outcome.message)
                // Do not keep dialing fallback endpoints on explicit auth/rejection/lock errors!
                if (lastErrorCode in TERMINAL_JOIN_ERROR_CODES) {
                    return failJoinOutcome(lastErrorCode, lastErrorMessage, localIdentity.deviceId)
                }
            }

            return failJoinOutcome(lastErrorCode, lastErrorMessage, localIdentity.deviceId)
        } finally {
            _state.update { it.copy(isSubmitting = false) }
        }
    }

    private suspend fun runJoinAttemptAgainstEndpoint(
        endpoint: String,
        localIdentity: com.destroyedteam.nemessixpaste.syncv4.group.LocalV4Identity,
        pin: String?,
        inviteUri: String?,
        expectedSessionIdB64: String?,
        expectedInviterDeviceId: String?,
        expectedInviterSignPubB64: String?,
        requestedRole: String,
    ): PairingV4JoinOutcome {
        // Step 1: GET /sync/v4/pairing/info
        val infoUrl = L1HttpCryptoHelper.normalizeHttpUrl(endpoint, "/sync/v4/pairing/info")
        val infoHttp =
            runCatching {
                client.get(infoUrl) {
                    timeout {
                        connectTimeoutMillis = 2_000L
                        requestTimeoutMillis = 5_000L
                        socketTimeoutMillis = 5_000L
                    }
                }
            }.getOrElse { err ->
                return PairingV4JoinOutcome(
                    paired = false,
                    localDeviceId = localIdentity.deviceId,
                    errorCode = "PAIRING_UNREACHABLE",
                    message = "Unable to connect to $endpoint: ${redactForLog(err.message ?: "network error")}",
                )
            }
        val infoBody = infoHttp.bodyAsText()
        if (!infoHttp.status.isSuccess()) {
            val errObj = runCatching { json.decodeFromString<PairingV4ErrorBody>(infoBody) }.getOrNull()
            return PairingV4JoinOutcome(
                paired = false,
                localDeviceId = localIdentity.deviceId,
                errorCode = errObj?.errorCode ?: "PAIRING_INFO_FAILED",
                message = redactForLog(errObj?.message ?: "Pairing info failed (${infoHttp.status.value})"),
            )
        }
        val info = json.decodeFromString<PairingV4InfoResponse>(infoBody)
        if (expectedSessionIdB64 != null && info.sessionIdB64 != expectedSessionIdB64) {
            return PairingV4JoinOutcome(
                paired = false,
                localDeviceId = localIdentity.deviceId,
                errorCode = "PAIRING_INVITE_SESSION_MISMATCH",
                message = "Remote peer sessionId does not match signed invite",
            )
        }
        if (expectedInviterDeviceId != null && info.aDeviceId != expectedInviterDeviceId) {
            return PairingV4JoinOutcome(
                paired = false,
                localDeviceId = localIdentity.deviceId,
                errorCode = "PAIRING_INVITE_IDENTITY_MISMATCH",
                message = "Remote peer deviceId does not match signed invite",
            )
        }
        if (expectedInviterSignPubB64 != null && info.aSignPubB64 != expectedInviterSignPubB64) {
            return PairingV4JoinOutcome(
                paired = false,
                localDeviceId = localIdentity.deviceId,
                errorCode = "PAIRING_INVITE_IDENTITY_MISMATCH",
                message = "Remote peer signing key does not match signed invite",
            )
        }

        // Step 2: SPAKE2 initiator start
        val startReq =
            buildJsonObject {
                put("sessionIdB64", info.sessionIdB64)
                put("aDeviceId", info.aDeviceId)
                put("bDeviceId", localIdentity.deviceId)
                if (inviteUri != null) {
                    put("inviteUri", inviteUri)
                    put("nowMs", nowMs())
                } else {
                    put("pin", pin ?: "")
                }
            }.toString()
        val started =
            crypto.spake2InitiatorStart(startReq).getOrElse { err ->
                return PairingV4JoinOutcome(
                    paired = false,
                    localDeviceId = localIdentity.deviceId,
                    errorCode = "PAIRING_SPAKE2_START_FAILED",
                    message = redactForLog(err.message ?: "Failed to start SPAKE2 initiator"),
                )
            }
        val initiatorHandle = started["handle"]!!.jsonPrimitive.long
        val pAB64 = started["pAB64"]!!.jsonPrimitive.content
        val nonceBB64 = started["nonceBB64"]!!.jsonPrimitive.content

        suspend fun buildMergeRequiredOutcome(
            localGroupId: String,
            localGroupName: String,
            localMemberCount: Int,
            spakeTranscriptHashB64: String? = null,
        ): PairingV4JoinOutcome {
            if (!spakeTranscriptHashB64.isNullOrBlank() && localGroupId.isNotBlank()) {
                val transcriptBytes = codecs.base64Decode(spakeTranscriptHashB64)
                val aeadKeyBytes =
                    try {
                        derivePairingMergeAeadKey(
                            spakeTranscriptHashBytes = transcriptBytes,
                            sessionId = info.sessionIdB64,
                            deviceIdA = localIdentity.deviceId,
                            deviceIdB = info.aDeviceId,
                            groupIdA = localGroupId,
                            groupIdB = info.aGroupId,
                        )
                    } finally {
                        transcriptBytes.fill(0)
                    }
                val now = nowMs()
                mutex.withLock {
                    pruneExpiredMergeSessionsLocked(now)
                    authenticatedMergeSessions.remove(info.sessionIdB64)?.zeroize()
                    authenticatedMergeSessions[info.sessionIdB64] =
                        AuthenticatedPairingMergeSession(
                            sessionId = info.sessionIdB64,
                            aeadKeyBytes = aeadKeyBytes,
                            localGroupId = localGroupId,
                            remoteGroupId = info.aGroupId,
                            peerDeviceId = info.aDeviceId,
                            peerSignPubB64 = info.aSignPubB64,
                            peerEndpoints = listOf(endpoint),
                            expiresAtMs = now + MERGE_SESSION_TTL_MS,
                            approvedWinnerGroupId = null,
                        )
                }
            }
            _state.update {
                it.copy(
                    pendingMerge =
                        PairingV4PendingMergePrompt(
                            sessionId = info.sessionIdB64,
                            localGroupId = localGroupId,
                            localGroupName = localGroupName.ifBlank { localGroupId },
                            localMemberCount = localMemberCount,
                            remoteGroupId = info.aGroupId,
                            remoteGroupName = info.aGroupName.ifBlank { info.aGroupId },
                            remoteMemberCount = info.aMemberCount,
                            peerDeviceId = info.aDeviceId,
                            peerEndpoints = listOf(endpoint),
                        ),
                    lastErrorCode = CODE_GROUP_MERGE_REQUIRED,
                    lastErrorMessage = "Explicit dual-admin GROUP_MERGE confirmation required",
                )
            }
            return PairingV4JoinOutcome(
                paired = false,
                requiresMergeConfirmation = true,
                groupId = info.aGroupId,
                localDeviceId = localIdentity.deviceId,
                peerDeviceId = info.aDeviceId,
                peerDeviceName = info.aDeviceName,
                errorCode = CODE_GROUP_MERGE_REQUIRED,
                message = "Explicit dual-admin GROUP_MERGE confirmation required",
            )
        }

        try {
            // Step 3: POST /sync/v4/pairing/hello (with automatic stateless cookie retry)
            val helloUrl = L1HttpCryptoHelper.normalizeHttpUrl(endpoint, "/sync/v4/pairing/hello")
            val authMethod = if (inviteUri != null) "TOKEN" else "PIN"
            var cookie: String? = null
            var helloResp: PairingV4HelloResponse? = null

            for (helloTry in 1..2) {
                val helloReq =
                    PairingV4HelloRequest(
                        sessionIdB64 = info.sessionIdB64,
                        bDeviceId = localIdentity.deviceId,
                        bSignPubB64 = localIdentity.signPublicKeyB64,
                        bKxPubB64 = localIdentity.kxPublicKeyB64,
                        pAB64 = pAB64,
                        nonceBB64 = nonceBB64,
                        authMethod = authMethod,
                        helloCookie = cookie,
                    )
                val httpResp =
                    client.post(helloUrl) {
                        timeout {
                            connectTimeoutMillis = 2_000L
                            requestTimeoutMillis = 8_000L
                            socketTimeoutMillis = 8_000L
                        }
                        contentType(ContentType.Application.Json)
                        setBody(TextContent(json.encodeToString(helloReq), ContentType.Application.Json))
                    }
                val bodyText = httpResp.bodyAsText()
                if (httpResp.status.isSuccess()) {
                    helloResp = json.decodeFromString<PairingV4HelloResponse>(bodyText)
                    break
                }
                val errBody = runCatching { json.decodeFromString<PairingV4ErrorBody>(bodyText) }.getOrNull()
                if (httpResp.status.value == 429 &&
                    errBody?.errorCode == CODE_COOKIE_REQUIRED &&
                    !errBody.helloCookie.isNullOrBlank() &&
                    helloTry == 1
                ) {
                    cookie = errBody.helloCookie
                    continue
                }
                return PairingV4JoinOutcome(
                    paired = false,
                    localDeviceId = localIdentity.deviceId,
                    errorCode = errBody?.errorCode ?: "PAIRING_HELLO_FAILED",
                    message = redactForLog(errBody?.message ?: "Pairing /hello failed (${httpResp.status.value})"),
                )
            }

            val hello =
                helloResp ?: return PairingV4JoinOutcome(
                    paired = false,
                    localDeviceId = localIdentity.deviceId,
                    errorCode = "PAIRING_HELLO_FAILED",
                    message = "Pairing /hello did not succeed",
                )

            if (hello.aDeviceId != info.aDeviceId ||
                hello.aSignPubB64 != info.aSignPubB64 ||
                hello.aGroupId != info.aGroupId
            ) {
                return failJoinOutcome(
                    "PAIRING_INVITE_IDENTITY_MISMATCH",
                    "Pairing identity or group changed during handshake",
                    localIdentity.deviceId,
                )
            }

            // Step 4: Build encrypted deviceContext & JoinIntent via SPAKE2 initiator verify
            val localGroup = runCatching { syncGroupService.getActiveGroup() }.getOrNull()
            val localMemberCount = runCatching { syncGroupService.getActiveMembers().size }.getOrDefault(1)
            val rawHwUuid = localHardwareUuidProvider()?.takeIf { it.isNotEmpty() }
            val hwUuidB64 = rawHwUuid?.let { codecs.base64Encode(it) }
            rawHwUuid?.fill(0)
            val devCtx =
                PairingV4DeviceContext(
                    osHardwareUuidB64 = hwUuidB64,
                    existingGroupId = localGroup?.groupId,
                    existingGroupName = localGroup?.groupName,
                    existingMemberCount = localMemberCount,
                    endpoints = localEndpointsProvider(),
                )
            val devCtxPlainB64 = codecs.base64Encode(json.encodeToString(devCtx).encodeToByteArray())

            val verifyCrypto =
                crypto
                    .spake2InitiatorVerify(
                        buildJsonObject {
                            put("handle", initiatorHandle)
                            put("pBB64", hello.pBB64)
                            put("nonceAB64", hello.nonceAB64)
                            put("aDeviceId", hello.aDeviceId)
                            put("aSignPubB64", hello.aSignPubB64)
                            put("aKxPubB64", hello.aKxPubB64)
                            put("aGroupId", hello.aGroupId)
                            put("aRosterHeadHashes", buildJsonArray { hello.aRosterHeadHashes.forEach { add(it) } })
                            put("expiresAtMs", hello.expiresAtMs)
                            put("aSigB64", hello.aSigB64)
                            put("bSignPubB64", localIdentity.signPublicKeyB64)
                            put("bSignSecretB64", localIdentity.signSecretKeyB64)
                            put("bKxPubB64", localIdentity.kxPublicKeyB64)
                            put("requestedRole", requestedRole)
                            put("displayName", localDeviceNameProvider().ifBlank { "NemessixPaste Device" })
                            put("platform", localPlatformProvider().ifBlank { "Desktop" })
                            put("deviceContextPlaintextB64", devCtxPlainB64)
                        }.toString(),
                    ).getOrElse { err ->
                        return PairingV4JoinOutcome(
                            paired = false,
                            localDeviceId = localIdentity.deviceId,
                            errorCode = "PAIRING_HELLO_ACK_INVALID",
                            message = redactForLog(err.message ?: "HelloAck verification failed"),
                        )
                    }

            val initiatorTranscriptHashB64 = verifyCrypto["spakeTranscriptHashB64"]!!.jsonPrimitive.content
            val verifyReq =
                PairingV4VerifyRequest(
                    attemptId = hello.attemptId,
                    sessionIdB64 = info.sessionIdB64,
                    bDeviceId = localIdentity.deviceId,
                    confirmBB64 = verifyCrypto["confirmBB64"]!!.jsonPrimitive.content,
                    joinIntent = verifyCrypto["joinIntent"]!!,
                    deviceContextCiphertextB64 = verifyCrypto["deviceContextCiphertextB64"]!!.jsonPrimitive.content,
                )

            // Step 5: POST /sync/v4/pairing/verify (allow up to 65s for interactive 1-click approval)
            val verifyUrl = L1HttpCryptoHelper.normalizeHttpUrl(endpoint, "/sync/v4/pairing/verify")
            val verifyHttp =
                client.post(verifyUrl) {
                    timeout {
                        connectTimeoutMillis = 2_000L
                        requestTimeoutMillis = APPROVAL_TIMEOUT_MS + 10_000L
                        socketTimeoutMillis = APPROVAL_TIMEOUT_MS + 10_000L
                    }
                    contentType(ContentType.Application.Json)
                    setBody(TextContent(json.encodeToString(verifyReq), ContentType.Application.Json))
                }
            val verifyBody = verifyHttp.bodyAsText()
            if (!verifyHttp.status.isSuccess()) {
                val errBody = runCatching { json.decodeFromString<PairingV4ErrorBody>(verifyBody) }.getOrNull()
                val legacyRevocation =
                    errBody?.errorCode == "PAIRING_ROSTER_COMMIT_FAILED" &&
                        errBody.message.contains("cannot re-add permanently revoked deviceId")
                if (errBody != null && (errBody.errorCode == CODE_DEVICE_REVOKED || legacyRevocation)) {
                    // Bind the new 409 response to this handshake before rotating a persistent identity.
                    if (!legacyRevocation) {
                        val signature = errBody.revocationSignatureB64
                        val verified =
                            signature != null &&
                                crypto
                                    .ed25519Verify(
                                        hello.aSignPubB64,
                                        revocationMessageB64(initiatorTranscriptHashB64, localIdentity.deviceId),
                                        signature,
                                    ).getOrDefault(false)
                        if (!verified) {
                            return failJoinOutcome(
                                "PAIRING_VERIFY_FAILED",
                                "Invalid revocation notice",
                                localIdentity.deviceId,
                            )
                        }
                    }
                    // Revocation in another group must never replace an independent multi-device roster.
                    if (localMemberCount > 1 && localGroup?.groupId != hello.aGroupId) {
                        return failJoinOutcome(CODE_DEVICE_REVOKED, errBody.message, localIdentity.deviceId)
                    }
                    return PairingV4JoinOutcome(
                        paired = false,
                        localDeviceId = localIdentity.deviceId,
                        peerDeviceId = hello.aDeviceId,
                        errorCode = CODE_DEVICE_REVOKED,
                        message = redactForLog(errBody.message),
                    )
                }
                if (errBody?.errorCode == CODE_GROUP_MERGE_REQUIRED) {
                    return buildMergeRequiredOutcome(
                        localGroupId = localGroup?.groupId.orEmpty(),
                        localGroupName = localGroup?.groupName.orEmpty(),
                        localMemberCount = localMemberCount,
                        spakeTranscriptHashB64 = initiatorTranscriptHashB64,
                    )
                }
                return PairingV4JoinOutcome(
                    paired = false,
                    localDeviceId = localIdentity.deviceId,
                    errorCode = errBody?.errorCode ?: "PAIRING_VERIFY_FAILED",
                    message = redactForLog(errBody?.message ?: "Pairing /verify failed (${verifyHttp.status.value})"),
                )
            }
            val verifyResp = json.decodeFromString<PairingV4VerifyResponse>(verifyBody)

            if (localGroup != null &&
                localMemberCount > 1 &&
                info.aGroupId != localGroup.groupId &&
                info.aMemberCount > 1
            ) {
                return buildMergeRequiredOutcome(
                    localGroupId = localGroup.groupId,
                    localGroupName = localGroup.groupName,
                    localMemberCount = localMemberCount,
                    spakeTranscriptHashB64 = initiatorTranscriptHashB64,
                )
            }

            // Step 6: Open GroupProvisionEnvelope & verify confirmA (consumes initiator handle in Rust)
            val opened =
                crypto
                    .spake2InitiatorOpenProvision(
                        buildJsonObject {
                            put("handle", initiatorHandle)
                            put("confirmAB64", verifyResp.confirmAB64)
                            put("provisionCiphertextB64", verifyResp.provisionCiphertextB64)
                        }.toString(),
                    ).getOrElse { err ->
                        return PairingV4JoinOutcome(
                            paired = false,
                            localDeviceId = localIdentity.deviceId,
                            errorCode = "PAIRING_PROVISION_INVALID",
                            message = redactForLog(err.message ?: "Failed to decrypt provision envelope"),
                        )
                    }

            val provisionPlain =
                codecs
                    .base64Decode(opened["provisionPlaintextB64"]!!.jsonPrimitive.content)
                    .decodeToString()
            val receiptMacB64 = opened["receiptMacB64"]!!.jsonPrimitive.content
            val provision = json.decodeFromString<GroupProvisionEnvelope>(provisionPlain)

            val peerEndpoints = (provision.inviterEndpoints + endpoint).distinct()
            val adopted =
                syncGroupService
                    .adoptProvisionEnvelope(
                        groupName = provision.groupName,
                        eventsJson = provision.eventsJson,
                        wrappedGskJson = provision.wrappedGskJson,
                        groupHintKeyB64 = provision.groupHintKeyB64,
                        inviterEndpoints = peerEndpoints,
                    ).getOrElse { err ->
                        if (err.message?.contains("MERGE_REQUIRED") == true && localGroup != null) {
                            return buildMergeRequiredOutcome(
                                localGroupId = localGroup.groupId,
                                localGroupName = localGroup.groupName,
                                localMemberCount = localMemberCount,
                                spakeTranscriptHashB64 = initiatorTranscriptHashB64,
                            )
                        }
                        return PairingV4JoinOutcome(
                            paired = false,
                            localDeviceId = localIdentity.deviceId,
                            errorCode = "PAIRING_ADOPT_FAILED",
                            message = redactForLog(err.message ?: "Failed to adopt provisioned SyncGroup"),
                        )
                    }

            // Step 7: POST /sync/v4/pairing/ack
            val ackUrl = L1HttpCryptoHelper.normalizeHttpUrl(endpoint, "/sync/v4/pairing/ack")
            runCatching {
                client.post(ackUrl) {
                    timeout {
                        connectTimeoutMillis = 2_000L
                        requestTimeoutMillis = 5_000L
                        socketTimeoutMillis = 5_000L
                    }
                    contentType(ContentType.Application.Json)
                    setBody(
                        TextContent(
                            json.encodeToString(
                                PairingV4AckRequest(
                                    attemptId = hello.attemptId,
                                    sessionIdB64 = info.sessionIdB64,
                                    receiptMacB64 = receiptMacB64,
                                ),
                            ),
                            ContentType.Application.Json,
                        ),
                    )
                }
            }.onFailure { err ->
                logger.warn { "Best-effort /sync/v4/pairing/ack failed: ${redactForLog(err.message ?: "error")}" }
            }

            runCatching { onPairingCompleted?.invoke(hello.aDeviceId, peerEndpoints) }
                .onFailure { logger.warn(it) { "onPairingCompleted callback failed for ${hello.aDeviceId}" } }

            return PairingV4JoinOutcome(
                paired = true,
                groupId = adopted.groupId,
                localDeviceId = localIdentity.deviceId,
                peerDeviceId = hello.aDeviceId,
                peerDeviceName = hello.aDeviceName,
                message = "Paired with ${hello.aDeviceName} (group=${adopted.groupName})",
            )
        } finally {
            crypto.handleClose(initiatorHandle)
        }
    }

    private suspend fun rotatePinInPlace() {
        mutex.withLock {
            val win = activeWindow ?: return@withLock
            val group = syncGroupService.getActiveGroup()
            val identity = syncGroupService.getLocalIdentity()
            val members = syncGroupService.getActiveMembers()
            val endpoints = localEndpointsProvider()

            cancelTimersLocked()
            closeActiveSecretsLocked()

            val nextState =
                createFreshWindowLocked(
                    groupId = group.groupId,
                    groupName = group.groupName,
                    memberCount = members.size,
                    identityDeviceId = identity.deviceId,
                    identityFingerprint = identity.shortFingerprint(),
                    signPubB64 = identity.signPublicKeyB64,
                    signSecretB64 = identity.signSecretKeyB64,
                    endpoints = endpoints,
                    role = win.inviteRole,
                    unattended = win.unattended,
                ).copy(
                    lastErrorCode = PairingV4RateLimiter.CODE_PIN_ROTATED,
                    lastErrorMessage = "PIN rotated after 3 failed attempts.",
                )
            _state.value = nextState
            scheduleWindowExpiryLocked(nextState.expiresAtMs)
        }
    }

    private fun createFreshWindowLocked(
        groupId: String,
        groupName: String,
        memberCount: Int,
        identityDeviceId: String,
        identityFingerprint: String,
        signPubB64: String,
        signSecretB64: String,
        endpoints: List<String>,
        role: String,
        unattended: Boolean,
    ): PairingV4WorkbenchState {
        val now = nowMs()
        val expiresAt = now + ACTIVE_WINDOW_MS
        val sessionIdBytes = CryptographyRandom.nextBytes(16)
        val sessionIdB64 = codecs.base64Encode(sessionIdBytes)
        val pin = generateCsprng6DigitPin()
        val ephemeralTokenBytes = CryptographyRandom.nextBytes(16)
        val ephemeralTokenB64 = codecs.base64Encode(ephemeralTokenBytes)
        val joinMode = if (unattended) "ONE_TIME_TOKEN_UNATTENDED" else "ONE_TIME_TOKEN_CONFIRM"

        val inviteUri =
            crypto
                .encodeInvite(
                    buildJsonObject {
                        put("sessionIdB64", sessionIdB64)
                        put("groupId", groupId)
                        put("inviterDeviceId", identityDeviceId)
                        put("inviterSignPubB64", signPubB64)
                        put("inviterSignSecretB64", signSecretB64)
                        put("inviterName", localDeviceNameProvider().ifBlank { "NemessixPaste Device" })
                        put("endpoints", buildJsonArray { endpoints.forEach { add(it) } })
                        put("relayHint", JsonNull)
                        put("joinMode", joinMode)
                        put("expiresAtMs", expiresAt)
                        put("ephemeralJoinTokenB64", ephemeralTokenB64)
                    }.toString(),
                ).getOrThrow()

        val tokenHandle =
            crypto
                .tokenMachineCreate(
                    buildJsonObject {
                        put("mode", joinMode)
                        put("createdAtMs", now)
                        put("ttlMs", ACTIVE_WINDOW_MS)
                        put("approvalTimeoutMs", APPROVAL_TIMEOUT_MS)
                    }.toString(),
                ).getOrThrow()["handle"]!!
                .jsonPrimitive.long

        val p4Tag = L1HttpCryptoHelper.bytesToHex(sessionIdBytes.copyOf(4))
        bonjourService?.setPairingV4Beacon(
            LocalPairingV4Beacon(
                p4Tag = p4Tag,
                deviceName = localDeviceNameProvider().ifBlank { "NemessixPaste Device" },
                deviceId = identityDeviceId,
                signPubFingerprint = identityFingerprint,
            ),
        )

        activeWindow =
            ActiveWindowSecrets(
                sessionIdBytes = sessionIdBytes,
                sessionIdB64 = sessionIdB64,
                pin = pin,
                ephemeralTokenB64 = ephemeralTokenB64,
                joinMode = joinMode,
                inviteRole = role,
                unattended = unattended,
                tokenMachineHandle = tokenHandle,
                expiresAtMs = expiresAt,
            )

        return _state.value.copy(
            windowOpen = true,
            inBackgroundGrace = false,
            windowLocked = false,
            sessionId = sessionIdB64,
            pin = pin,
            inviteUri = inviteUri,
            asciiQr = runCatching { asciiQrRenderer(inviteUri) }.getOrDefault(""),
            localDeviceId = identityDeviceId,
            localFingerprint = identityFingerprint,
            groupId = groupId,
            groupName = groupName,
            groupMemberCount = memberCount,
            localEndpoints = endpoints,
            joinMode = joinMode,
            inviteRole = role,
            unattendedEnabled = unattended,
            expiresAtMs = expiresAt,
            graceEndsAtMs = null,
            pendingApproval = null,
            lastErrorCode = null,
            lastErrorMessage = null,
            remainingPinAttempts = PairingV4RateLimiter.MAX_FAILURES_PER_PIN,
        )
    }

    private fun scheduleWindowExpiryLocked(expiresAtMs: Long) {
        windowExpiryJob?.cancel()
        val delayMs = (expiresAtMs - nowMs()).coerceAtLeast(1_000L)
        windowExpiryJob =
            scope.launch {
                delay(delayMs.milliseconds)
                closeWorkbench()
            }
    }

    private fun cancelTimersLocked() {
        windowExpiryJob?.cancel()
        windowExpiryJob = null
        backgroundGraceJob?.cancel()
        backgroundGraceJob = null
    }

    private fun closeActiveSecretsLocked() {
        activeWindow?.let { win ->
            crypto.handleClose(win.tokenMachineHandle)
            win.sessionIdBytes.fill(0)
        }
        activeWindow = null
        acceptorAttempts.values.forEach { crypto.handleClose(it.handle) }
        acceptorAttempts.clear()
    }

    private fun pruneStaleAttemptsLocked(now: Long) {
        val iter = acceptorAttempts.entries.iterator()
        while (iter.hasNext()) {
            val entry = iter.next()
            if (now - entry.value.createdAtMs > ATTEMPT_TTL_MS) {
                crypto.handleClose(entry.value.handle)
                iter.remove()
            }
        }
    }

    private fun pruneExpiredMergeSessionsLocked(now: Long) {
        val iter = authenticatedMergeSessions.entries.iterator()
        while (iter.hasNext()) {
            val entry = iter.next()
            if (now > entry.value.expiresAtMs) {
                entry.value.zeroize()
                claimedMergeSessions.remove(entry.key)
                iter.remove()
            }
        }
        while (authenticatedMergeSessions.size > MAX_AUTHENTICATED_MERGE_SESSIONS) {
            val oldestKey = authenticatedMergeSessions.keys.firstOrNull() ?: break
            claimedMergeSessions.remove(oldestKey)
            authenticatedMergeSessions.remove(oldestKey)?.zeroize()
        }
    }

    private suspend fun derivePairingMergeAeadKey(
        spakeTranscriptHashBytes: ByteArray,
        sessionId: String,
        deviceIdA: String,
        deviceIdB: String,
        groupIdA: String,
        groupIdB: String,
    ): ByteArray {
        val sortedDevices = listOf(deviceIdA, deviceIdB).sorted().joinToString("|")
        val sortedGroups = listOf(groupIdA, groupIdB).sorted().joinToString("|")
        val info = "np-v4-pairing-merge-aead-v1|$sessionId|$sortedDevices|$sortedGroups".encodeToByteArray()
        return CryptographyProvider.Default
            .get(HMAC)
            .keyDecoder(SHA256)
            .decodeFromByteArray(HMAC.Key.Format.RAW, spakeTranscriptHashBytes)
            .signatureGenerator()
            .generateSignature(info)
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

    private fun failJoinOutcome(
        code: String,
        message: String,
        localDeviceId: String,
    ): PairingV4JoinOutcome {
        val safe = redactForLog(message)
        _state.update { it.copy(lastErrorCode = code, lastErrorMessage = safe) }
        return PairingV4JoinOutcome(
            paired = false,
            localDeviceId = localDeviceId,
            errorCode = code,
            message = safe,
        )
    }

    private fun revocationMessageB64(
        transcriptHashB64: String,
        deviceId: String,
    ): String = codecs.base64Encode("np-v4-pairing-revoked:$transcriptHashB64:$deviceId".encodeToByteArray())

    private fun errorResponse(
        httpStatus: Int,
        errorCode: String,
        message: String,
        retryAfterMs: Long? = null,
        remainingPinAttempts: Int? = null,
        revocationSignatureB64: String? = null,
    ): PairingV4ServerResponse =
        PairingV4ServerResponse(
            httpStatus = httpStatus,
            bodyJson =
                json.encodeToString(
                    PairingV4ErrorBody(
                        errorCode = errorCode,
                        message = redactForLog(message),
                        retryAfterMs = retryAfterMs,
                        remainingPinAttempts = remainingPinAttempts,
                        revocationSignatureB64 = revocationSignatureB64,
                    ),
                ),
        )

    private fun redactForLog(text: String): String =
        crypto
            .redactInviteUris(text)
            .getOrElse { text.replace(INVITE_URI_FALLBACK_REGEX, "npp4://v4/<REDACTED>") }

    fun close() {
        beaconCollectorJob?.cancel()
        windowExpiryJob?.cancel()
        backgroundGraceJob?.cancel()
        activeWindow?.let { crypto.handleClose(it.tokenMachineHandle) }
        acceptorAttempts.values.forEach { crypto.handleClose(it.handle) }
        acceptorAttempts.clear()
        authenticatedMergeSessions.values.forEach { it.zeroize() }
        authenticatedMergeSessions.clear()
        claimedMergeSessions.clear()
        bonjourService?.setPairingV4Beacon(null)
        if (ownsHttpClient) {
            client.close()
        }
    }

    companion object {
        const val ACTIVE_WINDOW_MS: Long = 180_000L
        const val BACKGROUND_GRACE_MS: Long = 60_000L
        const val APPROVAL_TIMEOUT_MS: Long = 60_000L
        const val MAX_ACTIVE_ATTEMPTS: Int = 16
        private const val ATTEMPT_TTL_MS: Long = 120_000L
        private const val MERGE_SESSION_TTL_MS: Long = 300_000L
        private const val MAX_AUTHENTICATED_MERGE_SESSIONS: Int = 16
        const val CODE_COOKIE_REQUIRED: String = "PAIRING_COOKIE_REQUIRED"
        const val CODE_DEVICE_REVOKED = "PAIRING_DEVICE_REVOKED"
        const val CODE_GROUP_MERGE_REQUIRED: String = "GROUP_MERGE_REQUIRED"
        const val CODE_MERGE_AWAITING_PEER_APPROVAL: String = "PAIRING_MERGE_AWAITING_PEER_APPROVAL"
        const val CODE_ATTEMPTS_EXHAUSTED: String = "PAIRING_ATTEMPTS_EXHAUSTED"

        private val INVITE_URI_FALLBACK_REGEX = Regex("npp4://v4/\\S+")
        private const val PIN_SPACE = 1_000_000L
        private const val PIN_REJECTION_BOUND = (4_294_967_296L / PIN_SPACE) * PIN_SPACE

        private val TERMINAL_JOIN_ERROR_CODES =
            setOf(
                "PAIRING_VERIFY_FAILED",
                "PAIRING_REJECTED",
                "PAIRING_APPROVAL_TIMEOUT",
                "PAIRING_APPROVAL_BUSY",
                "PAIRING_INVITE_CONSUMED",
                "PAIRING_INVITE_INVALID",
                "PAIRING_INVITE_SESSION_MISMATCH",
                "PAIRING_INVITE_IDENTITY_MISMATCH",
                CODE_GROUP_MERGE_REQUIRED,
                CODE_DEVICE_REVOKED,
                PairingV4RateLimiter.CODE_WINDOW_LOCKED,
                PairingV4RateLimiter.CODE_PIN_ROTATED,
                PairingV4RateLimiter.CODE_SOURCE_BACKOFF,
                PairingV4RateLimiter.CODE_RATE_LIMITED,
            )

        /** Rejection-sampled CSPRNG 6-digit PIN (`000000..999999`), zero modulo bias. */
        internal fun generateCsprng6DigitPin(): String {
            while (true) {
                val bytes = CryptographyRandom.nextBytes(4)
                val u32 =
                    ((bytes[0].toLong() and 0xFF) shl 24) or
                        ((bytes[1].toLong() and 0xFF) shl 16) or
                        ((bytes[2].toLong() and 0xFF) shl 8) or
                        (bytes[3].toLong() and 0xFF)
                if (u32 < PIN_REJECTION_BOUND) {
                    return (u32 % PIN_SPACE).toString().padStart(6, '0')
                }
            }
        }
    }
}
