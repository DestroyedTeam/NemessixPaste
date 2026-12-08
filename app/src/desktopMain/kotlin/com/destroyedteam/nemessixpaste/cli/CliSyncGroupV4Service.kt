package com.destroyedteam.nemessixpaste.cli

import com.destroyedteam.nemessixpaste.db.syncgroup.GroupMemberRecord
import com.destroyedteam.nemessixpaste.syncv4.group.SyncGroupService
import com.destroyedteam.nemessixpaste.syncv4.pairing.PairingV4Coordinator
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray

/**
 * Bridges UDS `/cli/pair/v4/...` and `/cli/group/...` routes to [PairingV4Coordinator] and
 * [SyncGroupService], formatting exact JSON contracts required by the native CLI & Gate G6.
 */
class CliSyncGroupV4Service(
    private val syncGroupService: SyncGroupService,
    private val pairingV4Coordinator: PairingV4Coordinator,
    private val onInitiateGroupMerge: (
        suspend (targetEndpoint: String, winnerGroupId: String?) -> Result<CliMessageDto>
    )? = null,
) {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun openPairV4(request: CliPairV4OpenRequest): CliPairV4OpenResponse {
        val role = normalizeRole(request.role)
        val state = pairingV4Coordinator.openWorkbench(role = role, unattended = request.unattended)
        val inviteUri = state.inviteUri.orEmpty()
        val asciiQr = state.asciiQr?.takeIf { it.isNotBlank() } ?: renderAsciiQr(inviteUri)
        return CliPairV4OpenResponse(
            sessionId = state.sessionId.orEmpty(),
            pin = state.pin.orEmpty(),
            inviteUri = inviteUri,
            asciiQr = asciiQr,
            deviceId = state.localDeviceId,
            groupId = state.groupId,
            joinMode = state.joinMode,
            role = state.inviteRole,
            endpoints = state.localEndpoints,
            expiresAtMs = state.expiresAtMs,
        )
    }

    suspend fun joinPairV4(request: CliPairV4JoinRequest): CliPairV4JoinResponse {
        val role = normalizeRole(request.role)
        val outcome =
            pairingV4Coordinator.joinPeer(
                pin = request.pin,
                inviteUri = request.inviteUri,
                targetEndpoint = request.target,
                requestedRole = role,
            )
        return CliPairV4JoinResponse(
            paired = outcome.paired,
            groupId = outcome.groupId,
            deviceId = outcome.localDeviceId,
            peerDeviceId = outcome.peerDeviceId,
            peerDeviceName = outcome.peerDeviceName,
            pendingApproval = outcome.pendingApproval,
            requiresMergeConfirmation = outcome.requiresMergeConfirmation,
            errorCode = outcome.errorCode,
            message = outcome.message,
        )
    }

    suspend fun approvePairV4(request: CliPairV4ApproveRequest): Result<CliMessageDto> =
        pairingV4Coordinator
            .resolvePendingApproval(
                sessionId = request.sessionId,
                approve = request.approve,
                replaceExistingDeviceId = request.replaceExistingDeviceId,
            ).map {
                CliMessageDto(
                    if (request.approve) "Pairing approved." else "Pairing rejected.",
                )
            }

    suspend fun pairV4Status(): CliPairV4StatusResponse {
        val s = pairingV4Coordinator.state.value
        return CliPairV4StatusResponse(
            windowOpen = s.windowOpen,
            windowLocked = s.windowLocked,
            sessionId = s.sessionId,
            pin = s.pin,
            inviteUri = s.inviteUri,
            expiresAtMs = s.expiresAtMs.takeIf { it > 0L },
            graceEndsAtMs = s.graceEndsAtMs,
            discoveredPeers =
                s.discoveredBeacons.map { b ->
                    CliPairV4BeaconDto(
                        p4Tag = b.p4Tag,
                        deviceName = b.deviceName,
                        deviceId = b.deviceId,
                        signPubFingerprint = b.signPubFingerprint,
                        endpoints = b.endpoints,
                    )
                },
            pendingApproval =
                s.pendingApproval?.let { p ->
                    CliPairV4PendingApprovalDto(
                        sessionId = p.sessionId,
                        candidateDeviceId = p.candidateDeviceId,
                        candidateDeviceName = p.candidateDeviceName,
                        candidateFingerprint = p.candidateFingerprint,
                        requestedRole = p.requestedRole,
                        matchedExistingDeviceId = p.matchedExistingDeviceId,
                        matchedExistingOnline = p.matchedExistingOnline,
                    )
                },
            pendingMerge =
                s.pendingMerge?.let { pm ->
                    CliPairV4PendingMergeDto(
                        sessionId = pm.sessionId,
                        localGroupId = pm.localGroupId,
                        localGroupName = pm.localGroupName,
                        localMemberCount = pm.localMemberCount,
                        remoteGroupId = pm.remoteGroupId,
                        remoteGroupName = pm.remoteGroupName,
                        remoteMemberCount = pm.remoteMemberCount,
                        peerDeviceId = pm.peerDeviceId,
                    )
                },
        )
    }

    suspend fun cancelPairV4(sessionId: String): CliMessageDto {
        val current = pairingV4Coordinator.state.value
        if (current.sessionId == sessionId || sessionId.isBlank()) {
            pairingV4Coordinator.closeWorkbench()
        }
        return CliMessageDto("Pairing v4 session cancelled.")
    }

    suspend fun groupStatus(): CliGroupStatusDto {
        syncGroupService.ensureInitialized()
        syncGroupService.refreshStatusSnapshot()
        val snap =
            syncGroupService.status.value
                ?: error("SyncGroup status unavailable")

        val activeMembers = mutableListOf<CliGroupMemberDto>()
        val quarantined = mutableListOf<CliGroupMemberDto>()
        val revoked = mutableListOf<CliGroupRevokedDto>()

        snap.members.forEach { m ->
            val channel = snap.activeChannels[m.deviceId]
            val endorsementCount =
                runCatching { json.parseToJsonElement(m.endorsementsJson).jsonArray.size }.getOrDefault(0)
            val dto =
                CliGroupMemberDto(
                    deviceId = m.deviceId,
                    displayName = m.effectiveDisplayName(),
                    platform = m.platform,
                    role = m.role,
                    state = m.state,
                    isLocal = m.deviceId == snap.localDeviceId,
                    online = m.deviceId == snap.localDeviceId || channel != null,
                    endorsementCount = endorsementCount,
                    activeChannel =
                        channel?.let { ch ->
                            CliActiveChannelDto(
                                tier = ch.tier.wireName,
                                endpoint = ch.endpoint,
                                rttMs = ch.rttMs,
                                channelGeneration = ch.channelGeneration,
                            )
                        },
                )
            when (m.state) {
                GroupMemberRecord.STATE_ACTIVE -> activeMembers.add(dto)
                GroupMemberRecord.STATE_QUARANTINED -> quarantined.add(dto)
                GroupMemberRecord.STATE_REVOKED ->
                    revoked.add(
                        CliGroupRevokedDto(
                            deviceId = m.deviceId,
                            revokeEventId = m.addEventId,
                            reason = "REVOKED",
                        ),
                    )
            }
        }

        return CliGroupStatusDto(
            groupId = snap.groupId,
            groupName = snap.groupName,
            localDeviceId = snap.localDeviceId,
            compileStatus = snap.compileStatus,
            epoch = snap.epoch,
            activeKeyEpoch = snap.activeKeyEpoch,
            activeKeyEventId = snap.activeKeyEventId,
            headHashes = snap.headHashes,
            members = activeMembers,
            quarantined = quarantined,
            revoked = revoked,
            legacyPeers =
                snap.legacyPeers.map { lp ->
                    CliLegacyPeerDto(
                        appInstanceId = lp.appInstanceId,
                        deviceName = lp.deviceName,
                        migratedToV4 = lp.migratedToV4,
                        upgradeCode = lp.upgradeVerificationCode,
                    )
                },
        )
    }

    suspend fun groupMembers(): List<CliGroupMemberDto> = groupStatus().members

    suspend fun revokeMember(request: CliGroupRevokeRequest): Result<CliMessageDto> =
        syncGroupService
            .revokeMember(
                targetDeviceId = request.deviceId,
                reason = normalizeRevokeReason(request.reason),
            ).map { updated ->
                CliMessageDto(
                    "Revoked ${request.deviceId}; rotated SyncGroup to keyEpoch=${updated.activeKeyEpoch}.",
                )
            }

    suspend fun renameGroup(request: CliGroupRenameRequest): Result<CliMessageDto> =
        syncGroupService.renameGroup(request.name.trim()).map {
            CliMessageDto("Renamed SyncGroup to '${request.name.trim()}'.")
        }

    suspend fun mergeGroup(request: CliGroupMergeRequest): Result<CliGroupMergeResponse> {
        val requestedTarget = request.target?.trim()?.takeIf { it.isNotBlank() }
        val requestedPeerId = request.peerDeviceId?.trim()?.takeIf { it.isNotBlank() }
        val requestedWinner = request.winnerGroupId?.trim()?.takeIf { it.isNotBlank() }
        val pending = pairingV4Coordinator.state.value.pendingMerge

        if (pending != null &&
            requestedTarget == null &&
            (requestedPeerId == null || requestedPeerId == pending.peerDeviceId)
        ) {
            val chosenWinner =
                requestedWinner
                    ?: minOf(pending.localGroupId, pending.remoteGroupId)
            return pairingV4Coordinator
                .resolvePendingMerge(pending.sessionId, chosenWinner)
                .map {
                    val loser =
                        if (chosenWinner == pending.localGroupId) {
                            pending.remoteGroupId
                        } else {
                            pending.localGroupId
                        }
                    CliGroupMergeResponse(
                        merged = true,
                        winnerGroupId = chosenWinner,
                        loserGroupId = loser,
                        message = "Merged SyncGroups into winner $chosenWinner.",
                    )
                }
        }

        val resolvedTarget =
            requestedTarget
                ?: requestedPeerId?.let { peerId -> resolveMergeTargetEndpoint(peerId) }
        if (resolvedTarget != null) {
            val initiateHandler =
                onInitiateGroupMerge
                    ?: return Result.failure(
                        IllegalStateException(
                            "Live group merge initiation is unavailable for target '$resolvedTarget'.",
                        ),
                    )
            val previousGroupId =
                runCatching { syncGroupService.getActiveGroup().groupId }
                    .getOrNull()
                    ?.takeIf { it.isNotBlank() }
                    ?: syncGroupService.status.value?.groupId
            return initiateHandler(resolvedTarget, requestedWinner).map { msg ->
                val currentGroupId =
                    runCatching { syncGroupService.getActiveGroup().groupId }
                        .getOrNull()
                        ?.takeIf { it.isNotBlank() }
                        ?: syncGroupService.status.value?.groupId
                val winnerGroupId =
                    when {
                        currentGroupId != null && currentGroupId != previousGroupId -> currentGroupId
                        requestedWinner != null -> requestedWinner
                        else -> currentGroupId ?: previousGroupId.orEmpty()
                    }
                val loserGroupId =
                    previousGroupId?.takeIf { it.isNotBlank() && it != winnerGroupId }
                CliGroupMergeResponse(
                    merged = true,
                    winnerGroupId = winnerGroupId,
                    loserGroupId = loserGroupId,
                    message = msg.message,
                )
            }
        }

        return Result.failure(
            IllegalStateException(
                "No pending multi-group merge negotiation found; specify --target or --peer to initiate a merge.",
            ),
        )
    }

    private fun resolveMergeTargetEndpoint(peerDeviceId: String): String =
        pairingV4Coordinator.state.value.discoveredBeacons
            .firstOrNull { it.deviceId == peerDeviceId }
            ?.endpoints
            ?.firstOrNull { it.isNotBlank() }
            ?: syncGroupService.status.value
                ?.activeChannels
                ?.get(peerDeviceId)
                ?.endpoint
                ?.takeIf { it.isNotBlank() }
            ?: peerDeviceId

    companion object {
        fun normalizeRole(role: String): String =
            when (role.trim().uppercase()) {
                "MEMBER" -> "MEMBER"
                else -> "ADMIN"
            }

        fun normalizeRevokeReason(reason: String): String =
            when (reason.trim().uppercase()) {
                "COMPROMISED" -> "COMPROMISED"
                "REPLACED_REINSTALL" -> "REPLACED_REINSTALL"
                else -> "USER_REMOVED"
            }

        /**
         * Renders a compact UTF-8 half-block ASCII QR code using ZXing for terminal output.
         */
        fun renderAsciiQr(content: String): String {
            if (content.isBlank()) return ""
            return runCatching {
                val hints =
                    mapOf(
                        EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.L,
                        EncodeHintType.MARGIN to 1,
                    )
                val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, 0, 0, hints)
                val sb = StringBuilder()
                var y = 0
                while (y < matrix.height) {
                    for (x in 0 until matrix.width) {
                        val top = matrix.get(x, y)
                        val bottom = if (y + 1 < matrix.height) matrix.get(x, y + 1) else false
                        sb.append(
                            when {
                                top && bottom -> '█'
                                top && !bottom -> '▀'
                                !top && bottom -> '▄'
                                else -> ' '
                            },
                        )
                    }
                    sb.append('\n')
                    y += 2
                }
                sb.toString().trimEnd('\n')
            }.getOrDefault("")
        }
    }
}
