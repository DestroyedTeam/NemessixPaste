package com.destroyedteam.nemessixpaste.syncv4.runtime

import com.destroyedteam.nemessixpaste.db.syncgroup.GroupMemberRecord
import com.destroyedteam.nemessixpaste.db.syncgroup.SyncGroupDao
import com.destroyedteam.nemessixpaste.db.syncgroup.SyncGroupRecord
import com.destroyedteam.nemessixpaste.net.routing.LegacyUpgradeHttpRequest
import com.destroyedteam.nemessixpaste.net.routing.LegacyUpgradeHttpResponse
import com.destroyedteam.nemessixpaste.net.routing.PairingMergeExchangeRequest
import com.destroyedteam.nemessixpaste.net.routing.PairingMergeExchangeResponse
import com.destroyedteam.nemessixpaste.syncv4.group.LegacyBridgePeerView
import com.destroyedteam.nemessixpaste.syncv4.group.SyncGroupService
import com.destroyedteam.nemessixpaste.syncv4.pairing.PairingV4Coordinator
import com.destroyedteam.nemessixpaste.utils.DateUtils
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
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Coordinates cross-peer SyncGroup v4 control flows over HTTP (`M1B-G-02`, `M1B-G-06`):
 * 1. Bidirectional 1-Click Legacy v2/v3 -> SyncGroup v4 upgrade (`POST /sync/v4/legacy/upgrade`).
 * 2. Dual-Admin `GROUP_MERGE` co-signature exchange (`POST /sync/v4/pairing/merge`).
 */
class SyncV4PeerOrchestrator(
    private val syncGroupService: SyncGroupService,
    private val syncGroupDao: SyncGroupDao,
    private val pairingCoordinatorProvider: () -> PairingV4Coordinator?,
    private val localLegacyAppInstanceIdProvider: () -> String,
    private val localEndpointsProvider: suspend () -> List<String>,
    private val onPeerPaired: suspend (peerDeviceId: String, peerEndpoints: List<String>) -> Unit,
    httpClient: HttpClient? = null,
    private val nowMs: () -> Long = { DateUtils.nowEpochMilliseconds() },
) {
    private val logger = KotlinLogging.logger {}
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

    suspend fun handleIncomingLegacyUpgradeRequest(
        sourceIp: String,
        request: LegacyUpgradeHttpRequest,
    ): LegacyUpgradeHttpResponse {
        syncGroupService.ensureInitialized()
        val isKnownLegacy = syncGroupService.isLegacyBridgePeer(request.legacyAppInstanceId)
        val alreadyMigrated = syncGroupService.isLegacyMigratedToV4(request.legacyAppInstanceId)
        if (!isKnownLegacy && !alreadyMigrated) {
            logger.warn {
                "Rejected /sync/v4/legacy/upgrade from unknown legacyAppInstanceId=${request.legacyAppInstanceId} ip=$sourceIp"
            }
            return LegacyUpgradeHttpResponse(
                ok = false,
                errorCode = "LEGACY_UPGRADE_UNAUTHORIZED",
                message = "Caller is not a paired legacy peer",
            )
        }
        val expectedCode =
            syncGroupService.status.value
                ?.legacyPeers
                ?.firstOrNull { it.appInstanceId == request.legacyAppInstanceId }
                ?.upgradeVerificationCode
        if (!request.verificationCode.isNullOrBlank() &&
            !expectedCode.isNullOrBlank() &&
            request.verificationCode != expectedCode
        ) {
            return LegacyUpgradeHttpResponse(
                ok = false,
                errorCode = "LEGACY_UPGRADE_FORBIDDEN",
                message = "Legacy upgrade verification code mismatch",
            )
        }

        val localIdentity = syncGroupService.getLocalIdentity()
        val localLegacyId = localLegacyAppInstanceIdProvider()

        if (request.eventsJson.isEmpty()) {
            val targetGroupId = request.groupId?.takeIf { it.isNotBlank() }
            val inviterSignPub = request.inviterSignPubB64?.takeIf { it.isNotBlank() }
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
                        inviterDeviceId = request.peerDeviceId,
                        inviterSignPubB64 = inviterSignPub,
                        requestedRole = GroupMemberRecord.ROLE_ADMIN,
                    ).getOrElse { err ->
                        return LegacyUpgradeHttpResponse(
                            ok = false,
                            errorCode = "LEGACY_UPGRADE_JOIN_INTENT_FAILED",
                            message = err.message ?: "Failed to build JoinIntent",
                        )
                    }
            return LegacyUpgradeHttpResponse(
                ok = true,
                deviceId = localIdentity.deviceId,
                legacyAppInstanceId = localLegacyId,
                groupId = targetGroupId,
                joinIntentJson = joinIntent,
            )
        }

        val groupHintKeyB64 =
            request.groupHintKeyB64?.takeIf { it.isNotBlank() }
                ?: return LegacyUpgradeHttpResponse(
                    ok = false,
                    errorCode = "LEGACY_UPGRADE_BAD_REQUEST",
                    message = "groupHintKeyB64 is required for Phase 2 legacy upgrade",
                )

        val adopted =
            syncGroupService
                .adoptProvisionEnvelope(
                    groupName = request.groupName.orEmpty(),
                    eventsJson = request.eventsJson,
                    wrappedGskJson = request.wrappedGskJson,
                    groupHintKeyB64 = groupHintKeyB64,
                    inviterEndpoints = request.inviterEndpoints,
                    allowReplaceMultiMemberGroup = false,
                ).getOrElse { err ->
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
            groupId = adopted.groupId,
            deviceId = request.peerDeviceId,
            legacyAppInstanceId = request.legacyAppInstanceId,
            updatedAt = nowMs(),
        )
        syncGroupService.refreshStatusSnapshot()
        if (request.inviterEndpoints.isNotEmpty()) {
            runCatching { onPeerPaired(request.peerDeviceId, request.inviterEndpoints) }
        }
        return LegacyUpgradeHttpResponse(
            ok = true,
            deviceId = localIdentity.deviceId,
            legacyAppInstanceId = localLegacyId,
            groupId = adopted.groupId,
            groupName = adopted.groupName,
        )
    }

    suspend fun initiateRemoteLegacyUpgrade(legacyPeer: LegacyBridgePeerView): Result<SyncGroupRecord> =
        runCatching {
            val endpoint =
                legacyPeer.endpoint?.trim()?.takeIf { it.isNotEmpty() }
                    ?: error("Legacy peer ${legacyPeer.appInstanceId} has no reachable endpoint")
            val activeGroup = syncGroupService.ensureInitialized()
            val identity = syncGroupService.getLocalIdentity()
            val localLegacyId = localLegacyAppInstanceIdProvider()
            val localEndpoints = localEndpointsProvider()
            val url = "${normalizeHttpBaseUrl(endpoint)}/sync/v4/legacy/upgrade"

            val phase1Req =
                LegacyUpgradeHttpRequest(
                    legacyAppInstanceId = localLegacyId,
                    peerDeviceId = identity.deviceId,
                    groupId = activeGroup.groupId,
                    verificationCode = legacyPeer.upgradeVerificationCode,
                    inviterEndpoints = localEndpoints,
                    inviterSignPubB64 = identity.signPublicKeyB64,
                )
            val phase1Http =
                client.post(url) {
                    contentType(ContentType.Application.Json)
                    setBody(json.encodeToString(phase1Req))
                }
            val phase1Resp = json.decodeFromString<LegacyUpgradeHttpResponse>(phase1Http.bodyAsText())
            if (!phase1Http.status.isSuccess() || !phase1Resp.ok) {
                error(phase1Resp.errorCode ?: phase1Resp.message ?: "Phase 1 legacy upgrade failed")
            }
            val peerDeviceId =
                phase1Resp.deviceId?.takeIf { it.isNotBlank() }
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

            val phase2Req =
                LegacyUpgradeHttpRequest(
                    legacyAppInstanceId = localLegacyId,
                    peerDeviceId = identity.deviceId,
                    groupId = updatedGroup.groupId,
                    verificationCode = legacyPeer.upgradeVerificationCode,
                    inviterEndpoints = localEndpoints,
                    inviterSignPubB64 = identity.signPublicKeyB64,
                    groupName = updatedGroup.groupName,
                    eventsJson = allEvents,
                    wrappedGskJson = wrappedGskJson,
                    groupHintKeyB64 = groupHintKeyB64,
                )
            val phase2Http =
                client.post(url) {
                    contentType(ContentType.Application.Json)
                    setBody(json.encodeToString(phase2Req))
                }
            val phase2Resp = json.decodeFromString<LegacyUpgradeHttpResponse>(phase2Http.bodyAsText())
            if (!phase2Http.status.isSuccess() || !phase2Resp.ok) {
                error(phase2Resp.errorCode ?: phase2Resp.message ?: "Phase 2 legacy upgrade adoption failed")
            }

            runCatching { onPeerPaired(peerDeviceId, listOf(endpoint)) }
            updatedGroup
        }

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
        val coordinatorState = pairingCoordinatorProvider()?.state?.value
        val hasMatchingPendingMerge =
            coordinatorState?.pendingMerge?.let { pending ->
                (request.sessionId.isNullOrBlank() || pending.sessionId == request.sessionId) ||
                    pending.remoteGroupId == request.remoteGroupId
            } == true
        val hasOpenWindow = coordinatorState?.windowOpen == true
        if (!hasMatchingPendingMerge && !hasOpenWindow) {
            logger.warn { "Rejected unauthorized /sync/v4/pairing/merge from ip=$sourceIp" }
            return PairingMergeExchangeResponse(
                ok = false,
                errorCode = "PAIRING_MERGE_FORBIDDEN",
                message = "No active pairing window or pending merge prompt on this admin device",
            )
        }

        return when (request.action.trim().uppercase()) {
            ACTION_PROPOSE -> {
                syncGroupService
                    .signGroupMergeProposal(
                        winnerGroupId = request.winnerGroupId,
                        remoteGroupId = request.remoteGroupId,
                        remoteEventsJson = request.remoteEventsJson,
                    ).fold(
                        onSuccess = { cosig ->
                            PairingMergeExchangeResponse(
                                ok = true,
                                winnerGroupId = cosig.winnerGroupId,
                                loserGroupId = cosig.loserGroupId,
                                localGroupId = cosig.localGroupId,
                                localEventsJson = cosig.localEventsJson,
                                coSignerDeviceId = cosig.coSignerDeviceId,
                                coSignerSignPubB64 = cosig.coSignerSignPubB64,
                                coSignatureB64 = cosig.coSignatureB64,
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
                val coSignerDeviceId = request.remoteCoSignerDeviceId
                val coSignerSignPub = request.remoteCoSignerSignPubB64
                val coSig = request.remoteCoSignatureB64
                if (coSignerDeviceId.isNullOrBlank() || coSignerSignPub.isNullOrBlank() || coSig.isNullOrBlank()) {
                    return PairingMergeExchangeResponse(
                        ok = false,
                        errorCode = "PAIRING_MERGE_BAD_REQUEST",
                        message = "Co-signature fields are required for COMMIT",
                    )
                }
                syncGroupService
                    .executeGroupMerge(
                        remoteGroupId = request.remoteGroupId,
                        remoteEventsJson = request.remoteEventsJson,
                        remoteCoSignerDeviceId = coSignerDeviceId,
                        remoteCoSignerSignPubB64 = coSignerSignPub,
                        remoteCoSignatureB64 = coSig,
                        winnerGroupId = request.winnerGroupId,
                    ).fold(
                        onSuccess = { merged ->
                            if (request.remoteEndpoints.isNotEmpty()) {
                                runCatching { onPeerPaired(coSignerDeviceId, request.remoteEndpoints) }
                            }
                            PairingMergeExchangeResponse(
                                ok = true,
                                mergedGroupId = merged.groupId,
                                mergedEventsJson = syncGroupService.getAllRosterEventsJson(),
                                groupHintKeyB64 = syncGroupService.getGroupHintKeyB64(),
                                activeKeyEpoch = merged.activeKeyEpoch,
                            )
                        },
                        onFailure = { err ->
                            PairingMergeExchangeResponse(
                                ok = false,
                                errorCode = "PAIRING_MERGE_COMMIT_FAILED",
                                message = err.message ?: "Failed to commit GROUP_MERGE",
                            )
                        },
                    )
            }

            else ->
                PairingMergeExchangeResponse(
                    ok = false,
                    errorCode = "PAIRING_MERGE_BAD_REQUEST",
                    message = "Unknown pairing merge action=${request.action}",
                )
        }
    }

    suspend fun executeRemoteGroupMerge(
        targetEndpoint: String,
        winnerGroupId: String? = null,
        sessionId: String? = null,
    ): Result<SyncGroupRecord> =
        runCatching {
            val localGroup = syncGroupService.ensureInitialized()
            val localEvents = syncGroupService.getAllRosterEventsJson()
            val localEndpoints = localEndpointsProvider()
            val url = "${normalizeHttpBaseUrl(targetEndpoint)}/sync/v4/pairing/merge"

            val proposeHttp =
                client.post(url) {
                    contentType(ContentType.Application.Json)
                    setBody(
                        json.encodeToString(
                            PairingMergeExchangeRequest(
                                action = ACTION_PROPOSE,
                                sessionId = sessionId,
                                remoteGroupId = localGroup.groupId,
                                remoteEventsJson = localEvents,
                                winnerGroupId = winnerGroupId,
                                remoteEndpoints = localEndpoints,
                            ),
                        ),
                    )
                }
            val proposeResp = json.decodeFromString<PairingMergeExchangeResponse>(proposeHttp.bodyAsText())
            if (!proposeHttp.status.isSuccess() || !proposeResp.ok) {
                error(proposeResp.errorCode ?: proposeResp.message ?: "Remote GROUP_MERGE PROPOSE failed")
            }

            val remoteGroupId =
                proposeResp.localGroupId?.takeIf { it.isNotBlank() }
                    ?: error("Remote PROPOSE missing localGroupId")
            val remoteEvents =
                proposeResp.localEventsJson.takeIf { it.isNotEmpty() }
                    ?: error("Remote PROPOSE missing localEventsJson")
            val remoteCoSignerId =
                proposeResp.coSignerDeviceId?.takeIf { it.isNotBlank() }
                    ?: error("Remote PROPOSE missing coSignerDeviceId")
            val remoteCoSignerPub =
                proposeResp.coSignerSignPubB64?.takeIf { it.isNotBlank() }
                    ?: error("Remote PROPOSE missing coSignerSignPubB64")
            val remoteCoSig =
                proposeResp.coSignatureB64?.takeIf { it.isNotBlank() }
                    ?: error("Remote PROPOSE missing coSignatureB64")
            val effectiveWinner =
                winnerGroupId?.trim()?.takeIf { it.isNotEmpty() }
                    ?: proposeResp.winnerGroupId

            val localCoSig =
                syncGroupService
                    .signGroupMergeProposal(
                        winnerGroupId = effectiveWinner,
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
                                winnerGroupId = effectiveWinner,
                            ).getOrThrow()
                    val mergedEvents = syncGroupService.getAllRosterEventsJson()
                    val commitHttp =
                        client.post(url) {
                            contentType(ContentType.Application.Json)
                            setBody(
                                json.encodeToString(
                                    PairingMergeExchangeRequest(
                                        action = ACTION_COMMIT,
                                        sessionId = sessionId,
                                        remoteGroupId = committedLocal.groupId,
                                        remoteEventsJson = mergedEvents,
                                        winnerGroupId = effectiveWinner,
                                        remoteCoSignerDeviceId = localCoSig.coSignerDeviceId,
                                        remoteCoSignerSignPubB64 = localCoSig.coSignerSignPubB64,
                                        remoteCoSignatureB64 = localCoSig.coSignatureB64,
                                        groupHintKeyB64 = syncGroupService.getGroupHintKeyB64(),
                                        remoteEndpoints = localEndpoints,
                                    ),
                                ),
                            )
                        }
                    val commitResp = json.decodeFromString<PairingMergeExchangeResponse>(commitHttp.bodyAsText())
                    if (!commitHttp.status.isSuccess() || !commitResp.ok) {
                        error(commitResp.errorCode ?: commitResp.message ?: "Remote loser GROUP_MERGE COMMIT failed")
                    }
                    committedLocal
                } else {
                    val commitHttp =
                        client.post(url) {
                            contentType(ContentType.Application.Json)
                            setBody(
                                json.encodeToString(
                                    PairingMergeExchangeRequest(
                                        action = ACTION_COMMIT,
                                        sessionId = sessionId,
                                        remoteGroupId = localGroup.groupId,
                                        remoteEventsJson = localEvents,
                                        winnerGroupId = effectiveWinner,
                                        remoteCoSignerDeviceId = localCoSig.coSignerDeviceId,
                                        remoteCoSignerSignPubB64 = localCoSig.coSignerSignPubB64,
                                        remoteCoSignatureB64 = localCoSig.coSignatureB64,
                                        remoteEndpoints = localEndpoints,
                                    ),
                                ),
                            )
                        }
                    val commitResp = json.decodeFromString<PairingMergeExchangeResponse>(commitHttp.bodyAsText())
                    if (!commitHttp.status.isSuccess() || !commitResp.ok) {
                        error(commitResp.errorCode ?: commitResp.message ?: "Remote winner GROUP_MERGE COMMIT failed")
                    }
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
                            winnerGroupId = effectiveWinner,
                        ).getOrThrow()
                }

            runCatching { onPeerPaired(remoteCoSignerId, listOf(targetEndpoint)) }
            mergedGroup
        }

    fun close() {
        if (ownsHttpClient) {
            client.close()
        }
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
    }
}
