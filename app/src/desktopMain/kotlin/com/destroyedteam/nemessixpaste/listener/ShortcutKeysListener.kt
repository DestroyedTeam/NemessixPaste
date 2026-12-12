package com.destroyedteam.nemessixpaste.listener

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

interface ShortcutKeysListener {

    companion object {
        // Safety net only. Normally suppression is lifted the moment the complete injected
        // paste sequence is observed. macOS schedules the focus hand-off 200ms before
        // injection, so retain enough headroom for a temporarily busy UI/main queue.
        val PASTE_INJECTION_SUPPRESS_TIMEOUT = 2.seconds
        val PASTE_INJECTION_EVENT_ACK_TIMEOUT = 500.milliseconds
    }

    var editShortcutKeysMode: Boolean

    var currentKeys: MutableList<KeyboardKey>

    /**
     * Begin ignoring global shortcuts because NemessixPaste is about to inject the system
     * paste keystroke (Cmd+V / Ctrl+V) to perform a paste.
     *
     * That synthetic keystroke is delivered back to this global listener; if a paste
     * shortcut is bound to a colliding combination it would re-trigger the paste
     * endlessly, causing an infinite paste loop (issue #4500). Suppression is lifted as
     * soon as the injected keystroke is observed released (i.e. the simulation actually
     * finished), or after [timeout] as a safety net.
     */
    fun beginPasteSuppression(timeout: Duration): PasteSuppressionToken

    /**
     * Same contract as [beginPasteSuppression], but matches an explicit injected key sequence
     * instead of the user's configured paste chord.
     *
     * Some targets do not receive the macOS paste chord: the Android Emulator is pasted with
     * `Ctrl+V` (virtual key codes 59 + 9). Supplies `[VC_CONTROL, VC_V]` there so the injected
     * events are recognized as synthetic; `null` keeps the configured paste shortcut.
     */
    fun beginPasteSuppression(
        timeout: Duration,
        overrideKeyCodes: List<Int>?,
    ): PasteSuppressionToken = beginPasteSuppression(timeout)

    /**
     * Ends the pending phase only when [token] still owns it. Exact synthetic events already in
     * flight remain recognizable, but unrelated physical shortcuts immediately resume dispatch.
     */
    fun abortPasteSuppression(token: PasteSuppressionToken)

    /** Waits until the matching synthetic primary release is observed by the native listener. */
    suspend fun awaitPasteSuppressionCompletion(
        token: PasteSuppressionToken,
        timeout: Duration,
    ): Boolean = withTimeoutOrNull(timeout.inWholeMilliseconds) { token.completion.await() } == true
}

class PasteSuppressionToken internal constructor(
    val value: Long,
    internal val completion: CompletableDeferred<Boolean> = CompletableDeferred(),
) {
    override fun equals(other: Any?): Boolean = other is PasteSuppressionToken && value == other.value

    override fun hashCode(): Int = value.hashCode()

    override fun toString(): String = "PasteSuppressionToken($value)"
}
