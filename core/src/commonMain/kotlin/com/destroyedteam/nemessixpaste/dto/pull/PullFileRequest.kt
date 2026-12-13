package com.destroyedteam.nemessixpaste.dto.pull

import kotlinx.serialization.Serializable

@Serializable
data class PullFileRequest(
    val id: Long,
    val chunkIndex: Int,
    val originDeviceId: String? = null,
    val originSeq: Long? = null,
    val eventId: String? = null,
)
