package com.destroyedteam.nemessixpaste.sync

import com.destroyedteam.nemessixpaste.net.VersionRelation

data class ResolveCallback(
    val updateVersionRelation: (VersionRelation) -> Unit,
    val markPollFailure: suspend () -> Unit = {},
    val onComplete: () -> Unit = {},
)
