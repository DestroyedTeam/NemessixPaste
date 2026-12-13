package com.destroyedteam.nemessixpaste.syncv4.group

import com.destroyedteam.nemessixpaste.db.syncgroup.GroupMemberRecord
import com.destroyedteam.nemessixpaste.db.syncgroup.SyncGroupRecord
import com.destroyedteam.nemessixpaste.syncv4.routing.ActivePeerChannel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable

@Serializable
data class LocalV4Identity(
    val deviceId: String,
    val signPublicKeyB64: String,
    val kxPublicKeyB64: String,
    val signSecretKeyB64: String,
    val kxSecretKeyB64: String,
) {
    /** 8-char human-readable fingerprint prefix derived from deviceId/pub key (never secret). */
    fun shortFingerprint(): String =
        deviceId
            .removePrefix("npd_")
            .take(8)
            .chunked(4)
            .joinToString(" ")
}

@Serializable
data class SyncGroupConflictInfo(
    val revokeAByBEventId: String,
    val revokeBByAEventId: String,
    val adminADeviceId: String,
    val adminBDeviceId: String,
)

@Serializable
data class GroupMergeCoSigPayload(
    val winnerGroupId: String,
    val loserGroupId: String,
    val coSignerDeviceId: String,
    val coSignerSignPubB64: String,
    val coSignatureB64: String,
    val localGroupId: String,
    val localEventsJson: List<String>,
)

@Serializable
data class LegacyBridgePeerView(
    val appInstanceId: String,
    val deviceName: String,
    val platform: String,
    val migratedToV4: Boolean,
    val supportsV4Upgrade: Boolean,
    val upgradeVerificationCode: String? = null,
    val endpoint: String? = null,
    val awaitingLocalConfirmation: Boolean = false,
)

data class SyncGroupStatusSnapshot(
    val groupId: String,
    val groupName: String,
    val localDeviceId: String,
    val localRole: String,
    val compileStatus: String,
    val epoch: Long,
    val activeKeyEpoch: Long,
    val activeKeyEventId: String,
    val headHashes: List<String>,
    val members: List<GroupMemberRecord>,
    val activeChannels: Map<String, ActivePeerChannel> = emptyMap(),
    val conflict: SyncGroupConflictInfo? = null,
    val legacyPeers: List<LegacyBridgePeerView> = emptyList(),
)

/**
 * Core SyncGroup v4 domain coordinator contract shared by L1 transport, Pairing v4,
 * Desktop GUI (`ManagementDevicePane` / `ManagementPairingPane`), and UDS CLI server.
 */
interface SyncGroupService {
    val status: StateFlow<SyncGroupStatusSnapshot?>

    suspend fun ensureInitialized(): SyncGroupRecord

    suspend fun getLocalIdentity(): LocalV4Identity

    suspend fun getActiveGroup(): SyncGroupRecord

    suspend fun getActiveMembers(): List<GroupMemberRecord>

    suspend fun getAllRosterEventsJson(): List<String>

    suspend fun resetMembershipAndRotateIdentity(reason: String = "REVOKED"): Result<SyncGroupRecord> =
        Result.failure(UnsupportedOperationException("resetMembershipAndRotateIdentity not implemented"))

    suspend fun isDeviceRevoked(deviceId: String): Boolean = false

    suspend fun renameGroup(newName: String): Result<Unit>

    suspend fun addOrReplaceMember(
        joinIntentJson: String,
        computedMachineHint: String?,
        replaceDeviceId: String? = null,
    ): Result<SyncGroupRecord>

    suspend fun revokeMember(
        targetDeviceId: String,
        reason: String = "USER_REMOVED",
    ): Result<SyncGroupRecord>

    suspend fun endorseMemberIfNeeded(targetDeviceId: String): Result<Boolean>

    suspend fun ingestRemoteRosterEvents(
        eventsJson: List<String>,
        loserProofsByHash: Map<String, List<String>> = emptyMap(),
    ): Result<SyncGroupRecord>

    suspend fun maybeRunRotationLeaderConvergence(onlineAdminDeviceIds: List<String>): Result<Boolean>

    suspend fun resolveTwoAdminConflict(keepDeviceId: String): Result<SyncGroupRecord>

    suspend fun executeGroupMerge(
        remoteGroupId: String,
        remoteEventsJson: List<String>,
        remoteCoSignerDeviceId: String,
        remoteCoSignerSignPubB64: String,
        remoteCoSignatureB64: String,
        winnerGroupId: String? = null,
    ): Result<SyncGroupRecord>

    suspend fun signGroupMergeProposal(
        winnerGroupId: String?,
        remoteGroupId: String,
        remoteEventsJson: List<String>,
    ): Result<GroupMergeCoSigPayload> =
        Result.failure(UnsupportedOperationException("GROUP_MERGE proposal signing not implemented"))

    suspend fun adoptProvisionEnvelope(
        groupName: String,
        eventsJson: List<String>,
        wrappedGskJson: String?,
        groupHintKeyB64: String,
        inviterEndpoints: List<String>,
    ): Result<SyncGroupRecord>

    suspend fun adoptProvisionEnvelope(
        groupName: String,
        eventsJson: List<String>,
        wrappedGskJson: String?,
        groupHintKeyB64: String,
        inviterEndpoints: List<String>,
        allowReplaceMultiMemberGroup: Boolean,
    ): Result<SyncGroupRecord> =
        adoptProvisionEnvelope(
            groupName = groupName,
            eventsJson = eventsJson,
            wrappedGskJson = wrappedGskJson,
            groupHintKeyB64 = groupHintKeyB64,
            inviterEndpoints = inviterEndpoints,
        )

    /** Look up GSK by `(keyEpoch, keyEventId)` from the 2-epoch / 5-min grace cache (R2-AG-02). */
    suspend fun resolveGskForEnvelope(
        keyEpoch: Long,
        keyEventId: String,
    ): String?

    suspend fun getCurrentActiveGskB64(): String

    suspend fun getGroupHintKeyB64(): String

    // LegacyBridge & downgrade lock (RFC §6.1)
    suspend fun isLegacyMigratedToV4(legacyAppInstanceId: String): Boolean

    suspend fun isLegacyBridgePeer(legacyAppInstanceId: String): Boolean

    suspend fun confirmLegacyV2ToV4Upgrade(
        legacyAppInstanceId: String,
        peerDeviceId: String,
        joinIntentJson: String,
    ): Result<SyncGroupRecord>

    suspend fun buildLocalUpgradeJoinIntentJson(
        targetGroupId: String,
        inviterDeviceId: String,
        inviterSignPubB64: String,
        requestedRole: String = "ADMIN",
    ): Result<String> =
        Result.failure(UnsupportedOperationException("Legacy upgrade JoinIntent builder not implemented"))

    suspend fun initiateLegacyV2ToV4Upgrade(legacyAppInstanceId: String): Result<SyncGroupRecord> =
        Result.failure(UnsupportedOperationException("Legacy v2->v4 upgrade initiator not implemented"))

    /** Records explicit one-time local user confirmation for a legacy peer's 6-digit upgrade code (`R2-P0-02`). */
    suspend fun approveLegacyV2ToV4Upgrade(
        legacyAppInstanceId: String,
        verificationCode: String,
    ): Result<Unit> = Result.failure(UnsupportedOperationException("Legacy v2->v4 upgrade approval not implemented"))

    suspend fun isLegacyV2ToV4UpgradeApproved(
        legacyAppInstanceId: String,
        verificationCode: String,
    ): Boolean = false

    suspend fun consumeApprovedLegacyV2ToV4Upgrade(
        legacyAppInstanceId: String,
        verificationCode: String,
    ): Boolean = false

    suspend fun expectedLegacyUpgradeVerificationCode(legacyAppInstanceId: String): String? = null

    suspend fun recordIncomingLegacyUpgradePrompt(
        legacyAppInstanceId: String,
        peerDeviceId: String,
    ) {}

    suspend fun getLegacyAppInstanceIdForPeer(deviceId: String): String? = null

    fun updateActiveChannel(channel: ActivePeerChannel)

    fun refreshStatusSnapshot()
}
