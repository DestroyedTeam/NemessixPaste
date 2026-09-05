package com.destroyedteam.nemessixpaste.net.plugin

import com.destroyedteam.nemessixpaste.secure.SecureStore
import io.ktor.utils.io.*

@KtorDsl
class PluginConfig(
    val secureStore: SecureStore,
)
