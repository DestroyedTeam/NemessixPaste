package com.destroyedteam.nemessixpaste.db.syncgroup

data class SyncGroupRecord(
    val groupId: String,
    val groupName: String,
    val localDeviceId: String,
    val epoch: Long,
    val activeKeyEpoch: Long,
    val activeKeyEventId: String,
    val headHashesJson: String,
    val compileStatus: String,
    val activeGskEnc: ByteArray,
    val groupHintKeyEnc: ByteArray,
    val compiledRosterJson: String,
    val updatedAt: Long,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is SyncGroupRecord) return false
        return groupId == other.groupId &&
            groupName == other.groupName &&
            localDeviceId == other.localDeviceId &&
            epoch == other.epoch &&
            activeKeyEpoch == other.activeKeyEpoch &&
            activeKeyEventId == other.activeKeyEventId &&
            headHashesJson == other.headHashesJson &&
            compileStatus == other.compileStatus &&
            activeGskEnc.contentEquals(other.activeGskEnc) &&
            groupHintKeyEnc.contentEquals(other.groupHintKeyEnc) &&
            compiledRosterJson == other.compiledRosterJson &&
            updatedAt == other.updatedAt
    }

    override fun hashCode(): Int {
        var result = groupId.hashCode()
        result = 31 * result + groupName.hashCode()
        result = 31 * result + localDeviceId.hashCode()
        result = 31 * result + epoch.hashCode()
        result = 31 * result + activeKeyEpoch.hashCode()
        result = 31 * result + activeKeyEventId.hashCode()
        result = 31 * result + headHashesJson.hashCode()
        result = 31 * result + compileStatus.hashCode()
        result = 31 * result + activeGskEnc.contentHashCode()
        result = 31 * result + groupHintKeyEnc.contentHashCode()
        result = 31 * result + compiledRosterJson.hashCode()
        result = 31 * result + updatedAt.hashCode()
        return result
    }

    override fun toString(): String =
        "SyncGroupRecord(" +
            "groupId=$groupId, " +
            "groupName=$groupName, " +
            "localDeviceId=$localDeviceId, " +
            "epoch=$epoch, " +
            "activeKeyEpoch=$activeKeyEpoch, " +
            "activeKeyEventId=$activeKeyEventId, " +
            "compileStatus=$compileStatus, " +
            "activeGskEnc=<${activeGskEnc.size}B>, " +
            "groupHintKeyEnc=<${groupHintKeyEnc.size}B>, " +
            "updatedAt=$updatedAt" +
            ")"

    companion object {
        const val STATUS_CONVERGED: String = "CONVERGED"
        const val STATUS_CONFLICT_USER_RESOLVE: String = "CONFLICT_USER_RESOLVE"

        fun mapper(
            groupId: String,
            groupName: String,
            localDeviceId: String,
            epoch: Long,
            activeKeyEpoch: Long,
            activeKeyEventId: String,
            headHashesJson: String,
            compileStatus: String,
            activeGskEnc: ByteArray,
            groupHintKeyEnc: ByteArray,
            compiledRosterJson: String,
            updatedAt: Long,
        ): SyncGroupRecord =
            SyncGroupRecord(
                groupId = groupId,
                groupName = groupName,
                localDeviceId = localDeviceId,
                epoch = epoch,
                activeKeyEpoch = activeKeyEpoch,
                activeKeyEventId = activeKeyEventId,
                headHashesJson = headHashesJson,
                compileStatus = compileStatus,
                activeGskEnc = activeGskEnc,
                groupHintKeyEnc = groupHintKeyEnc,
                compiledRosterJson = compiledRosterJson,
                updatedAt = updatedAt,
            )
    }
}
