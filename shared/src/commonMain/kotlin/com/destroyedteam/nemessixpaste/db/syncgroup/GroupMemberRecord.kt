package com.destroyedteam.nemessixpaste.db.syncgroup

data class GroupMemberRecord(
    val groupId: String,
    val deviceId: String,
    val legacyAppInstanceId: String? = null,
    val migratedToV4: Boolean = false,
    val displayName: String,
    val noteName: String? = null,
    val platform: String,
    val role: String,
    val state: String,
    val signPublicKey: ByteArray,
    val kxPublicKey: ByteArray,
    val machineHint: String? = null,
    val addEventId: String,
    val endorsementsJson: String,
    val allowSend: Boolean = true,
    val allowReceive: Boolean = true,
    val updatedAt: Long,
) {
    fun effectiveDisplayName(): String = noteName?.takeIf { it.isNotBlank() } ?: displayName

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is GroupMemberRecord) return false
        return groupId == other.groupId &&
            deviceId == other.deviceId &&
            legacyAppInstanceId == other.legacyAppInstanceId &&
            migratedToV4 == other.migratedToV4 &&
            displayName == other.displayName &&
            noteName == other.noteName &&
            platform == other.platform &&
            role == other.role &&
            state == other.state &&
            signPublicKey.contentEquals(other.signPublicKey) &&
            kxPublicKey.contentEquals(other.kxPublicKey) &&
            machineHint == other.machineHint &&
            addEventId == other.addEventId &&
            endorsementsJson == other.endorsementsJson &&
            allowSend == other.allowSend &&
            allowReceive == other.allowReceive &&
            updatedAt == other.updatedAt
    }

    override fun hashCode(): Int {
        var result = groupId.hashCode()
        result = 31 * result + deviceId.hashCode()
        result = 31 * result + (legacyAppInstanceId?.hashCode() ?: 0)
        result = 31 * result + migratedToV4.hashCode()
        result = 31 * result + displayName.hashCode()
        result = 31 * result + (noteName?.hashCode() ?: 0)
        result = 31 * result + platform.hashCode()
        result = 31 * result + role.hashCode()
        result = 31 * result + state.hashCode()
        result = 31 * result + signPublicKey.contentHashCode()
        result = 31 * result + kxPublicKey.contentHashCode()
        result = 31 * result + (machineHint?.hashCode() ?: 0)
        result = 31 * result + addEventId.hashCode()
        result = 31 * result + endorsementsJson.hashCode()
        result = 31 * result + allowSend.hashCode()
        result = 31 * result + allowReceive.hashCode()
        result = 31 * result + updatedAt.hashCode()
        return result
    }

    companion object {
        const val ROLE_ADMIN: String = "ADMIN"
        const val ROLE_MEMBER: String = "MEMBER"

        const val STATE_ACTIVE: String = "ACTIVE"
        const val STATE_QUARANTINED: String = "QUARANTINED"
        const val STATE_REVOKED: String = "REVOKED"

        fun mapper(
            groupId: String,
            deviceId: String,
            legacyAppInstanceId: String?,
            migratedToV4: Boolean,
            displayName: String,
            noteName: String?,
            platform: String,
            role: String,
            state: String,
            signPublicKey: ByteArray,
            kxPublicKey: ByteArray,
            machineHint: String?,
            addEventId: String,
            endorsementsJson: String,
            allowSend: Boolean,
            allowReceive: Boolean,
            updatedAt: Long,
        ): GroupMemberRecord =
            GroupMemberRecord(
                groupId = groupId,
                deviceId = deviceId,
                legacyAppInstanceId = legacyAppInstanceId,
                migratedToV4 = migratedToV4,
                displayName = displayName,
                noteName = noteName,
                platform = platform,
                role = role,
                state = state,
                signPublicKey = signPublicKey,
                kxPublicKey = kxPublicKey,
                machineHint = machineHint,
                addEventId = addEventId,
                endorsementsJson = endorsementsJson,
                allowSend = allowSend,
                allowReceive = allowReceive,
                updatedAt = updatedAt,
            )
    }
}
