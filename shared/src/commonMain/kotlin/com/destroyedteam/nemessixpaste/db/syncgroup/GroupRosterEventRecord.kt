package com.destroyedteam.nemessixpaste.db.syncgroup

data class GroupRosterEventRecord(
    val eventId: String,
    val groupId: String,
    val height: Long,
    val eventBytes: ByteArray,
    val receivedAt: Long,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is GroupRosterEventRecord) return false
        return eventId == other.eventId &&
            groupId == other.groupId &&
            height == other.height &&
            eventBytes.contentEquals(other.eventBytes) &&
            receivedAt == other.receivedAt
    }

    override fun hashCode(): Int {
        var result = eventId.hashCode()
        result = 31 * result + groupId.hashCode()
        result = 31 * result + height.hashCode()
        result = 31 * result + eventBytes.contentHashCode()
        result = 31 * result + receivedAt.hashCode()
        return result
    }

    companion object {
        fun mapper(
            eventId: String,
            groupId: String,
            height: Long,
            eventBytes: ByteArray,
            receivedAt: Long,
        ): GroupRosterEventRecord =
            GroupRosterEventRecord(
                eventId = eventId,
                groupId = groupId,
                height = height,
                eventBytes = eventBytes,
                receivedAt = receivedAt,
            )
    }
}
