package com.destroyedteam.nemessixpaste.db.syncgroup

data class OriginWatermarkRecord(
    val groupId: String,
    val originDeviceId: String,
    val highSeq: Long = 0L,
    val seenBitmap: ByteArray = ByteArray(BITMAP_BYTES),
    val updatedAt: Long,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is OriginWatermarkRecord) return false
        return groupId == other.groupId &&
            originDeviceId == other.originDeviceId &&
            highSeq == other.highSeq &&
            seenBitmap.contentEquals(other.seenBitmap) &&
            updatedAt == other.updatedAt
    }

    override fun hashCode(): Int {
        var result = groupId.hashCode()
        result = 31 * result + originDeviceId.hashCode()
        result = 31 * result + highSeq.hashCode()
        result = 31 * result + seenBitmap.contentHashCode()
        result = 31 * result + updatedAt.hashCode()
        return result
    }

    companion object {
        const val BITMAP_BYTES: Int = 32

        fun mapper(
            groupId: String,
            originDeviceId: String,
            highSeq: Long,
            seenBitmap: ByteArray,
            updatedAt: Long,
        ): OriginWatermarkRecord =
            OriginWatermarkRecord(
                groupId = groupId,
                originDeviceId = originDeviceId,
                highSeq = highSeq,
                seenBitmap = seenBitmap,
                updatedAt = updatedAt,
            )
    }
}
