package com.destroyedteam.nemessixpaste.db.syncgroup

data class SeenSyncEventRecord(
    val groupId: String,
    val originDeviceId: String,
    val eventId: String,
    val originSeq: Long,
    val receivedAt: Long,
) {
    companion object {
        fun mapper(
            groupId: String,
            originDeviceId: String,
            eventId: String,
            originSeq: Long,
            receivedAt: Long,
        ): SeenSyncEventRecord =
            SeenSyncEventRecord(
                groupId = groupId,
                originDeviceId = originDeviceId,
                eventId = eventId,
                originSeq = originSeq,
                receivedAt = receivedAt,
            )
    }
}
