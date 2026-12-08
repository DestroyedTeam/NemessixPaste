package com.destroyedteam.nemessixpaste.syncv4.pairing

import com.destroyedteam.nemessixpaste.syncv4.contracts.PairingV4Beacon
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable

@Serializable
data class PairingV4PendingApproval(
    val sessionId: String,
    val candidateDeviceId: String,
    val candidateDeviceName: String,
    val candidatePlatform: String,
    val candidateFingerprint: String,
    val requestedRole: String,
    val matchedExistingDeviceId: String? = null,
    val matchedExistingDeviceName: String? = null,
    val matchedExistingOnline: Boolean = false,
    val createdAtMs: Long,
    val deadlineMs: Long,
)

@Serializable
data class PairingV4PendingMergePrompt(
    val sessionId: String,
    val localGroupId: String,
    val localGroupName: String,
    val localMemberCount: Int,
    val remoteGroupId: String,
    val remoteGroupName: String,
    val remoteMemberCount: Int,
    val peerDeviceId: String,
    val peerEndpoints: List<String> = emptyList(),
)

data class PairingV4WorkbenchState(
    val windowOpen: Boolean = false,
    val inBackgroundGrace: Boolean = false,
    val windowLocked: Boolean = false,
    val sessionId: String? = null,
    val pin: String? = null,
    val inviteUri: String? = null,
    val asciiQr: String? = null,
    val localDeviceId: String = "",
    val localFingerprint: String = "",
    val groupId: String = "",
    val groupName: String = "",
    val groupMemberCount: Int = 1,
    val localEndpoints: List<String> = emptyList(),
    val joinMode: String = "ONE_TIME_TOKEN_CONFIRM",
    val inviteRole: String = "ADMIN",
    val unattendedEnabled: Boolean = false,
    val expiresAtMs: Long = 0L,
    val graceEndsAtMs: Long? = null,
    val discoveredBeacons: List<PairingV4Beacon> = emptyList(),
    val pendingApproval: PairingV4PendingApproval? = null,
    val pendingMerge: PairingV4PendingMergePrompt? = null,
    val lastErrorCode: String? = null,
    val lastErrorMessage: String? = null,
    val remainingPinAttempts: Int = 3,
    val lastPairedPeerName: String? = null,
    val isSubmitting: Boolean = false,
)

@Serializable
data class PairingV4JoinOutcome(
    val paired: Boolean,
    val groupId: String? = null,
    val localDeviceId: String? = null,
    val peerDeviceId: String? = null,
    val peerDeviceName: String? = null,
    val pendingApproval: Boolean = false,
    val requiresMergeConfirmation: Boolean = false,
    val errorCode: String? = null,
    val message: String,
)

/**
 * Unified Pairing v4 coordinator driving both the single-page Desktop GUI workbench
 * and `/cli/pair/v4/...` UDS endpoints, as well as `/sync/v4/pairing/{info,hello,verify,ack}`.
 */
interface PairingV4Coordinator {
    val state: StateFlow<PairingV4WorkbenchState>

    /** Opens or renews the Pairing v4 workbench immediately (zero-wait 6-digit PIN + signed QR + npp4://). */
    suspend fun openWorkbench(
        role: String = "ADMIN",
        unattended: Boolean = false,
    ): PairingV4WorkbenchState

    /** Enters 60s background grace window instead of immediately killing pairing on Alt-Tab / tab switch. */
    suspend fun enterBackgroundGrace()

    /** Returns from background grace to full 3-minute active rolling window. */
    suspend fun resumeForeground()

    /** Rotates a fresh 6-digit PIN + sessionId + signed `npp4://` URI. */
    suspend fun refreshCode(
        role: String? = null,
        unattended: Boolean? = null,
    ): PairingV4WorkbenchState

    /** Explicit user unlock after 10-failure window lock. */
    suspend fun unlockWindow(): PairingV4WorkbenchState

    /** Closes workbench immediately (explicit cancel / shutdown). */
    suspend fun closeWorkbench()

    /** Joins a peer via 6-digit PIN (auto-locked beacon or explicit `target`), or via signed `npp4://` URI. */
    suspend fun joinPeer(
        pin: String? = null,
        inviteUri: String? = null,
        targetEndpoint: String? = null,
        requestedRole: String = "ADMIN",
    ): PairingV4JoinOutcome

    /** Approves or rejects a pending `ONE_TIME_TOKEN_CONFIRM` / reinstall / clone VM pairing request. */
    suspend fun resolvePendingApproval(
        sessionId: String,
        approve: Boolean,
        replaceExistingDeviceId: String? = null,
    ): Result<Unit>

    /** Resolves a pending dual-admin `GROUP_MERGE` prompt by explicitly choosing the winner groupId. */
    suspend fun resolvePendingMerge(
        sessionId: String,
        winnerGroupId: String,
    ): Result<Unit>
}
