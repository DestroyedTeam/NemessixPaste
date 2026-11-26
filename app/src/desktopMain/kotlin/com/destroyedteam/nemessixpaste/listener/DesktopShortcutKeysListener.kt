package com.destroyedteam.nemessixpaste.listener

import androidx.compose.runtime.mutableStateListOf
import com.destroyedteam.nemessixpaste.platform.Platform
import com.destroyedteam.nemessixpaste.utils.DateUtils.nowEpochMilliseconds
import com.github.kwhat.jnativehook.keyboard.NativeKeyEvent
import com.github.kwhat.jnativehook.keyboard.NativeKeyListener
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration

class DesktopShortcutKeysListener(
    private val platform: Platform,
    private val shortcutKeys: ShortcutKeys,
    private val nativeInputEventSuppressor: NativeInputEventSuppressor = ReflectiveNativeInputEventSuppressor,
    private val portalShortcuts: Boolean = false,
) : ShortcutKeysListener,
    NativeKeyListener {

    private val keyboardKeys = getDesktopKeyboardKeys(platform)

    private val comparator = keyboardKeys.getComparator()

    private val groupKeys = keyboardKeys.groupModifierKeys

    @Volatile
    override var editShortcutKeysMode: Boolean = false

    private val pasteSuppressionLock = Any()

    private var pasteSuppressing: Boolean = false

    private var pasteSuppressionPending: Boolean = false

    private var nextPasteSuppressionToken: Long = 0L

    private var activePasteSuppressionToken: PasteSuppressionToken? = null

    private var pasteSuppressDeadlineMillis: Long = 0L

    private var injectedPastePrimaryPressed: Boolean = false

    private var pasteInjectionKeyDownSequence: List<Int> = emptyList()

    private var pasteInjectionKeyDownIndex: Int = 0

    private var pasteInjectionPrimaryKeyCode: Int? = null

    private var pasteInjectionModifierMask: Int = 0

    /**
     * Primary keys whose press was consumed as an exclusive global shortcut. Keeping
     * the key latched until its physical release prevents auto-repeat from toggling the
     * shelf while an independently injected paste uses the same V key code.
     */
    private val consumedPressedKeyCodes = ConcurrentHashMap.newKeySet<Int>()

    override var currentKeys: MutableList<KeyboardKey> = mutableStateListOf()

    override fun beginPasteSuppression(timeout: Duration): PasteSuppressionToken =
        synchronized(pasteSuppressionLock) {
            val injectionSequence = pasteKeys().map { it.code }
            val token = PasteSuppressionToken(++nextPasteSuppressionToken)
            activePasteSuppressionToken?.completion?.complete(false)
            pasteInjectionKeyDownSequence = injectionSequence
            pasteInjectionKeyDownIndex = 0
            pasteInjectionPrimaryKeyCode =
                injectionSequence.lastOrNull { keyCode -> groupKeys[false]?.containsKey(keyCode) == true }
            pasteInjectionModifierMask = injectionSequence.fold(0) { mask, keyCode -> mask or modifierMask(keyCode) }
            injectedPastePrimaryPressed = false
            pasteSuppressDeadlineMillis = nowEpochMilliseconds() + timeout.inWholeMilliseconds
            pasteSuppressing = true
            pasteSuppressionPending = true
            activePasteSuppressionToken = token
            token
        }

    override fun abortPasteSuppression(token: PasteSuppressionToken) {
        synchronized(pasteSuppressionLock) {
            if (activePasteSuppressionToken == token && pasteSuppressionIsActive()) {
                // Do not discard the exact matcher: synthetic events may already have been posted
                // by native code. Cleanup mode lets only those events bypass the recognizer; every
                // mismatching physical event is processed normally.
                enterPasteSuppressionCleanupMode()
            }
        }
    }

    private fun resetPasteInjectionSequence() {
        pasteInjectionKeyDownSequence = emptyList()
        pasteInjectionKeyDownIndex = 0
        pasteInjectionPrimaryKeyCode = null
        pasteInjectionModifierMask = 0
        injectedPastePrimaryPressed = false
        activePasteSuppressionToken = null
        pasteSuppressionPending = false
    }

    private fun pasteKeys(): List<KeyboardKey> =
        shortcutKeys.shortcutKeysCore.value
            .keys[DesktopShortcutKeys.PASTE]
            .orEmpty()

    /**
     * Paste injectors on every desktop target emit the configured key-downs in their
     * stored order. Requiring that complete sequence prevents a held physical V repeat
     * from masquerading as our synthetic V after Shift has already been released.
     */
    private fun classifyPasteInjectionPress(nativeEvent: NativeKeyEvent): PasteInjectionEvent =
        synchronized(pasteSuppressionLock) {
            if (!pasteSuppressionIsActive()) {
                return@synchronized PasteInjectionEvent.INACTIVE
            }

            val sequence = pasteInjectionKeyDownSequence
            val index = pasteInjectionKeyDownIndex
            val matchesSynthetic =
                index in sequence.indices &&
                    nativeEvent.keyCode == sequence[index] &&
                    nativeEvent.modifiers and ALL_MODIFIER_MASK == pasteInjectionModifierMask
            if (!matchesSynthetic) {
                // A new physical chord (notably Shift+Cmd+V) must be allowed to reach the shortcut
                // recognizer. Keep only an exact-event cleanup matcher for any A events in flight.
                enterPasteSuppressionCleanupMode()
                return@synchronized PasteInjectionEvent.INACTIVE
            }

            pasteInjectionKeyDownIndex = index + 1
            if (nativeEvent.keyCode == pasteInjectionPrimaryKeyCode) {
                injectedPastePrimaryPressed = true
            }
            PasteInjectionEvent.SYNTHETIC
        }

    private fun classifyPasteInjectionRelease(nativeEvent: NativeKeyEvent): PasteInjectionEvent =
        synchronized(pasteSuppressionLock) {
            if (!pasteSuppressionIsActive()) {
                return@synchronized PasteInjectionEvent.INACTIVE
            }

            if (
                nativeEvent.keyCode == pasteInjectionPrimaryKeyCode &&
                injectedPastePrimaryPressed &&
                nativeEvent.modifiers and ALL_MODIFIER_MASK == 0
            ) {
                activePasteSuppressionToken?.completion?.complete(true)
                resetPasteInjectionSequence()
                pasteSuppressing = false
                PasteInjectionEvent.SYNTHETIC
            } else {
                PasteInjectionEvent.INACTIVE
            }
        }

    /** Must be called with [pasteSuppressionLock] held. */
    private fun enterPasteSuppressionCleanupMode() {
        if (!pasteSuppressionPending) return
        pasteSuppressionPending = false
        activePasteSuppressionToken?.completion?.complete(false)
        pasteSuppressDeadlineMillis =
            minOf(
                pasteSuppressDeadlineMillis,
                nowEpochMilliseconds() + PASTE_ABORT_CLEANUP_MILLIS,
            )
    }

    /** Must be called with [pasteSuppressionLock] held. */
    private fun pasteSuppressionIsActive(): Boolean {
        if (!pasteSuppressing) return false
        if (pasteSuppressDeadlineMillis - nowEpochMilliseconds() > 0) return true

        activePasteSuppressionToken?.completion?.complete(false)
        resetPasteInjectionSequence()
        pasteSuppressing = false
        return false
    }

    private fun modifierMask(keyCode: Int): Int =
        when (keyCode) {
            NativeKeyEvent.VC_SHIFT -> NativeKeyEvent.SHIFT_MASK
            NativeKeyEvent.VC_CONTROL -> NativeKeyEvent.CTRL_MASK
            NativeKeyEvent.VC_ALT -> NativeKeyEvent.ALT_MASK
            NativeKeyEvent.VC_META -> NativeKeyEvent.META_MASK
            else -> 0
        }

    override fun nativeKeyPressed(nativeEvent: NativeKeyEvent) {
        // A portal chord is exclusive and must never toggle twice when XWayland also
        // delivers it to the focused app. Escape remains local; editing still records keys.
        if (portalShortcuts && !editShortcutKeysMode && nativeEvent.keyCode != NativeKeyEvent.VC_ESCAPE) return
        if (!editShortcutKeysMode) {
            // Ignore our injected paste in the shortcut recognizer, but never consume
            // it from the foreground application. Only the complete configured key-down
            // sequence is treated as synthetic; a held recall-key repeat remains exclusive.
            when (classifyPasteInjectionPress(nativeEvent)) {
                PasteInjectionEvent.SYNTHETIC -> return
                PasteInjectionEvent.INACTIVE -> Unit
            }
            if (nativeEvent.keyCode in consumedPressedKeyCodes) {
                nativeInputEventSuppressor.suppress(nativeEvent)
                return
            }

            val suppressNativeEvent =
                shortcutKeys.shortcutKeysCore.value.eventConsumer
                    .accept(nativeEvent)
            if (suppressNativeEvent) {
                consumedPressedKeyCodes.add(nativeEvent.keyCode)
                nativeInputEventSuppressor.suppress(nativeEvent)
            }
        } else {
            val list: MutableList<KeyboardKeyDefine> = mutableListOf()
            val combineKeys = groupKeys[true]!!
            for (value in combineKeys.values) {
                if (value.match(nativeEvent)) {
                    list.add(value)
                }
            }

            val noCombineKeys = groupKeys[false]!!
            noCombineKeys[nativeEvent.keyCode]?.let {
                list.add(it)
            }

            currentKeys.clear()
            currentKeys.addAll(list.sortedWith(comparator))
        }
    }

    override fun nativeKeyReleased(nativeEvent: NativeKeyEvent) {
        when (classifyPasteInjectionRelease(nativeEvent)) {
            PasteInjectionEvent.SYNTHETIC -> {
                // The matching synthetic primary-key press/release completed. Keep a
                // still-held physical recall key latched until its own later release.
                return
            }
            PasteInjectionEvent.INACTIVE -> Unit
        }

        if (consumedPressedKeyCodes.remove(nativeEvent.keyCode) && !platform.isMacos()) {
            // On macOS, swallowing KeyUp inside the CGEventTap can leave the primary key stuck
            // down in kCGEventSourceStateHIDSystemState while KeyDown + repeats are already
            // blocked. Let KeyUp propagate on macOS so OS HID state always releases cleanly.
            nativeInputEventSuppressor.suppress(nativeEvent)
        }
    }

    private enum class PasteInjectionEvent {
        INACTIVE,
        SYNTHETIC,
    }

    private companion object {
        const val PASTE_ABORT_CLEANUP_MILLIS: Long = 1_000L
        const val ALL_MODIFIER_MASK: Int =
            NativeKeyEvent.SHIFT_MASK or
                NativeKeyEvent.CTRL_MASK or
                NativeKeyEvent.ALT_MASK or
                NativeKeyEvent.META_MASK
    }
}
