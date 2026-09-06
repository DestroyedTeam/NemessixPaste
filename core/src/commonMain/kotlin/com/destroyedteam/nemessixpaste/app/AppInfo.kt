package com.destroyedteam.nemessixpaste.app

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

const val AppName: String = "NemessixPaste"

@Serializable
data class AppInfo(
    val appInstanceId: String,
    val appVersion: String,
    val appRevision: String,
    val userName: String,
    val pairingVersion: Int? = null,
) {

    fun displayVersion(): String = "$appVersion${if (appRevision == "Unknown") "" else " ($appRevision)"}"

    override fun toString(): String = Json.encodeToString(this)
}
