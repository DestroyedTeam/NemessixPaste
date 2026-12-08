package com.destroyedteam.nemessixpaste.db.syncgroup

data class PasteEventIndexRecord(
    val groupId: String,
    val originDeviceId: String,
    val eventId: String,
    val originSeq: Long,
    val contentSha256: String,
    val canonicalImageSha256: String? = null,
    val pasteDataId: Long? = null,
    val transferState: String,
    val manifestJson: String? = null,
    val createdAt: Long,
) {
    companion object {
        const val TRANSFER_STATE_COMPLETE: String = "COMPLETE"
        const val TRANSFER_STATE_LAZY_PENDING: String = "LAZY_PENDING"
        const val TRANSFER_STATE_PARTIAL: String = "PARTIAL"

        fun mapper(
            groupId: String,
            originDeviceId: String,
            eventId: String,
            originSeq: Long,
            contentSha256: String,
            canonicalImageSha256: String?,
            pasteDataId: Long?,
            transferState: String,
            manifestJson: String?,
            createdAt: Long,
        ): PasteEventIndexRecord =
            PasteEventIndexRecord(
                groupId = groupId,
                originDeviceId = originDeviceId,
                eventId = eventId,
                originSeq = originSeq,
                contentSha256 = contentSha256,
                canonicalImageSha256 = canonicalImageSha256,
                pasteDataId = pasteDataId,
                transferState = transferState,
                manifestJson = manifestJson,
                createdAt = createdAt,
            )
    }
}
