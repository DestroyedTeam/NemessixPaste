package com.destroyedteam.nemessixpaste.cli

import kotlinx.serialization.Serializable

/**
 * Version of the local /cli HTTP API served over the Unix domain socket.
 * Bump when the wire contract changes in a way the CLI must know about.
 * 2: GET /cli/paste/{id}/image raw-RGBA transcode endpoint (sixel support).
 * 3: GET /cli/pair/token acceptor-side pairing code endpoint.
 * 4: SyncGroup v4 /cli/pair/v4/... and /cli/group/... endpoints.
 */
const val CLI_API_VERSION = 4

/** Response headers carrying the exact dimensions of a transcoded image. */
const val CLI_IMAGE_WIDTH_HEADER = "X-Image-Width"
const val CLI_IMAGE_HEIGHT_HEADER = "X-Image-Height"

const val CLI_ENDPOINT_FILE_NAME = "cli-endpoint.json"

/**
 * Secondary discovery pointer a DEVELOPMENT app (`./gradlew app:run`) writes
 * into the installed app's default user-data directory, so a PATH-installed
 * CLI can find the dev instance whose real endpoint file lives in the repo's
 * dev user dir. Production and test apps never write it.
 */
const val CLI_DEV_ENDPOINT_FILE_NAME = "cli-endpoint.dev.json"

/**
 * Wire DTOs for the /cli API.
 *
 * The CLI binary (Kotlin/Native, :cli module) defines its own mirror of these
 * classes and parses with ignoreUnknownKeys; the JSON field names below are the
 * contract. Only add fields, never change the meaning of existing ones.
 * CliDtoContractTest pins the serialized form.
 */
@Serializable
data class CliStatusDto(
    val appVersion: String,
    val appInstanceId: String,
    val apiVersion: Int,
    val port: Int,
    val pasteboardListening: Boolean,
    val deviceCount: Int,
    val pasteCount: Long,
)

@Serializable
data class CliPasteSummaryDto(
    val id: Long,
    val typeName: String,
    val source: String?,
    val size: Long,
    val tagged: Boolean,
    val createTime: Long,
    val preview: String,
    val remote: Boolean,
)

@Serializable
data class CliPasteListDto(
    val items: List<CliPasteSummaryDto>,
    val total: Long,
)

@Serializable
data class CliPasteDetailDto(
    val id: Long,
    val typeName: String,
    val source: String?,
    val size: Long,
    val tagged: Boolean,
    val createTime: Long,
    val remote: Boolean,
    val hash: String,
    /** Human-readable summary (HTML/RTF converted to plain text). */
    val content: String?,
    /** Content exactly as stored (HTML/RTF keep their source markup). */
    val rawContent: String?,
    /**
     * Absolute paths of the stored payload files (image/file pastes only,
     * empty otherwise). The CLI runs on the same machine, so it reads the
     * bytes directly instead of streaming them over the socket.
     */
    val filePaths: List<String> = emptyList(),
)

@Serializable
data class CliDeviceDto(
    val appInstanceId: String,
    val deviceName: String,
    val noteName: String?,
    val platform: String,
    val appVersion: String,
    val connectState: Int,
    val connectHostAddress: String?,
    val port: Int,
    val allowSend: Boolean,
    val allowReceive: Boolean,
)

@Serializable
data class CliTagDto(
    val id: Long,
    val name: String,
    val color: Long,
)

@Serializable
data class CliTagCreateRequest(
    val name: String,
)

@Serializable
data class CliCopyRequest(
    val text: String,
)

@Serializable
data class CliCopyResponse(
    val id: Long,
)

@Serializable
data class CliPasteUpdateRequest(
    val content: String,
    /** Hash of the paste as the editor read it; the update is CAS'd on it. */
    val expectedHash: String,
)

@Serializable
data class CliConfigSetRequest(
    val key: String,
    val value: String,
)

@Serializable
data class CliMessageDto(
    val message: String,
)

@Serializable
data class CliNearbyDeviceDto(
    val appInstanceId: String,
    val deviceName: String,
    val platform: String,
    val appVersion: String,
    val pairingVersion: Int?,
    /** [com.destroyedteam.nemessixpaste.sync.PairingCredentialType] name the local peer would negotiate. */
    val credentialType: String,
)

@Serializable
data class CliPairInitiateRequest(
    val appInstanceId: String,
)

@Serializable
data class CliPairSessionDto(
    val sessionId: String,
    val appInstanceId: String,
    val deviceName: String,
    /** "SAS_CODE" or "V3_PIN"; QR-only peers are refused at initiate. */
    val credentialType: String,
    /** v3 only: acceptor identity-key fingerprint for out-of-band comparison. */
    val peerFingerprint: String?,
    /** v3 only: epoch millis after which the displayed PIN rotates. */
    val pinExpiresAt: Long?,
)

@Serializable
data class CliPairSubmitRequest(
    val sessionId: String,
    val code: String,
)

@Serializable
data class CliPairSubmitResultDto(
    val paired: Boolean,
    /** When false the session is closed; a new `initiate` is required. */
    val retryable: Boolean,
    val message: String,
)

@Serializable
data class CliPairCancelRequest(
    val sessionId: String,
)

@Serializable
data class CliPairRequestDto(
    val appInstanceId: String,
    /** Best-effort display name; null when the peer is not known locally. */
    val deviceName: String?,
    /**
     * The 6-digit pairing code for THIS request: a v2 SAS (zero-padded) or a
     * v3 PIN, per [credentialType].
     */
    val token: String,
    /**
     * [CliPairCredential.V2_SAS] or [CliPairCredential.V3_PIN]. Defaults keep
     * both directions of version skew safe: an older CLI ignores the field, an
     * older app omits it and the newer CLI assumes v2.
     */
    val credentialType: String = CliPairCredential.V2_SAS,
    /** v3 only: epoch millis when the current PIN generation expires. */
    val pinExpiresAt: Long? = null,
    /** v3 only: the rotation generation the PIN belongs to. */
    val tokenGeneration: Long? = null,
)

object CliPairCredential {
    const val V2_SAS = "v2-sas"
    const val V3_PIN = "v3-pin"
}

/** How a GET /cli/pair/token request asks to arm the v3 acceptance window. */
enum class CliTokenArm {
    /** First fetch of a CLI invocation: opens the window, resets the guess budget. */
    START,

    /** Poll of the same invocation: extends an open window, never resets the budget. */
    RENEW,
    ;

    companion object {
        /** Parses the `arm` query parameter; null for absent or unknown values. */
        fun fromQuery(value: String?): CliTokenArm? =
            when (value) {
                "start" -> START
                "renew" -> RENEW
                else -> null
            }
    }
}

@Serializable
data class CliPairTokenDto(
    /**
     * One entry per pending v2 key exchange and per active v3 acceptor session
     * showing a PIN, each carrying its own code — never a single global token,
     * which under concurrent pairings could pair one requester's name with
     * another requester's code.
     */
    val requests: List<CliPairRequestDto>,
)

// ---------------------------------------------------------------------------
// SyncGroup v4 & Pairing v4 CLI Wire DTOs (CLI_API_VERSION = 4, RFC-004 §4.6)
// ---------------------------------------------------------------------------

@Serializable
data class CliPairV4OpenRequest(
    val role: String = "ADMIN",
    val unattended: Boolean = false,
)

@Serializable
data class CliPairV4OpenResponse(
    val sessionId: String,
    val pin: String,
    val inviteUri: String,
    val asciiQr: String,
    val deviceId: String,
    val groupId: String,
    val joinMode: String,
    val role: String,
    val endpoints: List<String>,
    val expiresAtMs: Long,
)

@Serializable
data class CliPairV4JoinRequest(
    val pin: String? = null,
    val inviteUri: String? = null,
    val target: String? = null,
    val role: String = "ADMIN",
)

@Serializable
data class CliPairV4JoinResponse(
    val paired: Boolean,
    val groupId: String? = null,
    val deviceId: String? = null,
    val peerDeviceId: String? = null,
    val peerDeviceName: String? = null,
    val pendingApproval: Boolean = false,
    val requiresMergeConfirmation: Boolean = false,
    val errorCode: String? = null,
    val message: String,
)

@Serializable
data class CliPairV4ApproveRequest(
    val sessionId: String,
    val approve: Boolean = true,
    val replaceExistingDeviceId: String? = null,
)

@Serializable
data class CliPairV4BeaconDto(
    val p4Tag: String,
    val deviceName: String,
    val deviceId: String,
    val signPubFingerprint: String,
    val endpoints: List<String>,
)

@Serializable
data class CliPairV4PendingApprovalDto(
    val sessionId: String,
    val candidateDeviceId: String,
    val candidateDeviceName: String,
    val candidateFingerprint: String,
    val requestedRole: String,
    val matchedExistingDeviceId: String? = null,
    val matchedExistingOnline: Boolean = false,
)

@Serializable
data class CliPairV4PendingMergeDto(
    val sessionId: String,
    val localGroupId: String,
    val localGroupName: String,
    val localMemberCount: Int,
    val remoteGroupId: String,
    val remoteGroupName: String,
    val remoteMemberCount: Int,
    val peerDeviceId: String,
)

@Serializable
data class CliPairV4StatusResponse(
    val windowOpen: Boolean,
    val windowLocked: Boolean,
    val sessionId: String? = null,
    val pin: String? = null,
    val inviteUri: String? = null,
    val expiresAtMs: Long? = null,
    val graceEndsAtMs: Long? = null,
    val discoveredPeers: List<CliPairV4BeaconDto> = emptyList(),
    val pendingApproval: CliPairV4PendingApprovalDto? = null,
    val pendingMerge: CliPairV4PendingMergeDto? = null,
)

@Serializable
data class CliActiveChannelDto(
    val tier: String,
    val endpoint: String,
    val rttMs: Double? = null,
    val channelGeneration: Long,
)

@Serializable
data class CliGroupMemberDto(
    val deviceId: String,
    val displayName: String,
    val platform: String,
    val role: String,
    val state: String,
    val isLocal: Boolean = false,
    val online: Boolean = false,
    val endorsementCount: Int = 0,
    val activeChannel: CliActiveChannelDto? = null,
)

@Serializable
data class CliGroupRevokedDto(
    val deviceId: String,
    val revokeEventId: String,
    val reason: String,
    val replacementDeviceId: String? = null,
)

@Serializable
data class CliLegacyPeerDto(
    val appInstanceId: String,
    val deviceName: String,
    val migratedToV4: Boolean,
    val upgradeCode: String? = null,
)

@Serializable
data class CliGroupStatusDto(
    val groupId: String,
    val groupName: String,
    val localDeviceId: String,
    val compileStatus: String,
    val epoch: Long,
    val activeKeyEpoch: Long,
    val activeKeyEventId: String,
    val headHashes: List<String>,
    val members: List<CliGroupMemberDto>,
    val quarantined: List<CliGroupMemberDto> = emptyList(),
    val revoked: List<CliGroupRevokedDto> = emptyList(),
    val legacyPeers: List<CliLegacyPeerDto> = emptyList(),
)

@Serializable
data class CliGroupRevokeRequest(
    val deviceId: String,
    val reason: String = "USER_REMOVED",
)

@Serializable
data class CliGroupMergeRequest(
    val peerDeviceId: String? = null,
    val target: String? = null,
    val winnerGroupId: String? = null,
)

@Serializable
data class CliGroupMergeResponse(
    val merged: Boolean,
    val winnerGroupId: String,
    val loserGroupId: String? = null,
    val message: String,
)

@Serializable
data class CliGroupRenameRequest(
    val name: String,
)
