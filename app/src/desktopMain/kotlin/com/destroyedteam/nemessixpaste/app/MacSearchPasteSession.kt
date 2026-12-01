package com.destroyedteam.nemessixpaste.app

/** Exact recall/capture lease identity, not a capability claim about an application or AX role. */
data class MacSearchPasteSession(
    val generation: Long,
    val presentationId: Long,
    val captureId: Long,
) {
    val inputSession: String get() = "mac-shelf:$generation:$presentationId:$captureId"
}

/** A factory made before a real native session exists can never adopt a later recall. */
internal fun frozenMacSearchPasteAction(
    session: MacSearchPasteSession?,
    execute: suspend (MacSearchPasteSession) -> Unit,
): suspend () -> Unit = { if (session != null) execute(session) }

/** Caller holds searchWindowFocusStateLock across this check AND tryAcquire. */
internal fun claimMacSearchPasteGeneration(
    currentGeneration: Long,
    expectedGeneration: Long?,
    identityMatches: Boolean,
    tryAcquire: (Long) -> Boolean,
): Long =
    if (
        currentGeneration <= 0L ||
        !identityMatches ||
        (expectedGeneration != null && (expectedGeneration <= 0L || expectedGeneration != currentGeneration)) ||
        !tryAcquire(currentGeneration)
    ) {
        0L
    } else {
        currentGeneration
    }
