package com.destroyedteam.nemessixpaste.sync

interface SyncResolverApi {
    suspend fun emitEvent(event: SyncEvent)
}
