package com.destroyedteam.nemessixpaste.config

import kotlinx.serialization.Serializable

@Serializable
data class AppMetadata(
    val appInstanceId: String,
)
