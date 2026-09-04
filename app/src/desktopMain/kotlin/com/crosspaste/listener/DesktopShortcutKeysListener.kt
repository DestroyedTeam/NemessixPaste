package com.crosspaste.listener

import androidx.compose.runtime.mutableStateListOf
import com.crosspaste.platform.Platform
import com.crosspaste.utils.DateUtils.nowEpochMilliseconds
import com.github.kwhat.jnativehook.keyboard.NativeKeyEvent
import com.github.kwhat.jnativehook.keyboard.NativeKeyListener
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration

class DesktopShortcutKeysListener(
    platform: Platform,
    private val shortcutKeys: ShortcutKeys,
    private val nativeInputEventSuppressor: NativeInputEventSuppressor = ReflectiveNativeInputEventSuppressor,
) : ShortcutKeysListener,
    NativeKeyListener {

    private val keyboardKeys = getDesktopKeyboardKeys(platform)

    private val comparator = keyboardKeys.getComparator()

    private val groupKeys = keyboardKeys.groupModifierKeys

    @Volatile
    override var editShortcutKeysMode: Boolean = false

    private val pasteSuppressionLock = Any()

    private var pasteSuppressing: Boolean = false

    private var pasteSuppressDeadlineMillis: Long = 0L

    private var injectedPastePrimaryPressed: Boolean = false

    private var pasteInjectionKeyDownSequence: List<Int> = emptyList()

    private var pasteInjectionKeyDownIndex: Int = 0

    private var pasteInjectionPrimaryKeyCode: Int? = null

    /**
     * Primary keys whose press was consumed as an exclusive global shortcut. Keeping
     * the key latched until its physical release prevents auto-repeat from toggling the
     * shelf while an independently injected paste uses the same V key code.
     */
    private val consumedPressedKeyCodes = ConcurrentHashMap.newKeySet<Int>()

    override var currentKeys: MutableList<KeyboardKey> = mutableStateListOf()

    override fun beginPasteSuppression(timeout: Duration) {
        synchronized(pasteSuppressionLock) {
            val injectionSequence = pasteKeys().map { it.code }
            pasteInjectionKeyDownSequence = injectionSequence
            pasteInjectionKeyDownIndex = 0
            pasteInjectionPrimaryKeyCode =
                injectionSequence.lastOrNull { keyCode -> groupKeys[false]?.containsKey(keyCode) == true }
            injectedPastePrimaryPressed = false
            pasteSuppressDeadlineMillis = nowEpochMilliseconds() + timeout.inWholeMilliseconds
            pasteSuppressing = true
        }
    }

    private fun resetPasteInjectionSequence() {
        pasteInjectionKeyDownSequence = emptyList()
        pasteInjectionKeyDownIndex = 0
        pasteInjectionPrimaryKeyCode = null
        injectedPastePrimaryPressed = false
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
            if (index !in sequence.indices || nativeEvent.keyCode != sequence[index]) {
                return@synchronized PasteInjectionEvent.PENDING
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

            if (nativeEvent.keyCode == pasteInjectionPrimaryKeyCode && injectedPastePrimaryPressed) {
                resetPasteInjectionSequence()
                pasteSuppressing = false
                PasteInjectionEvent.SYNTHETIC
            } else {
                PasteInjectionEvent.PENDING
            }
        }

    /** Must be called with [pasteSuppressionLock] held. */
    private fun pasteSuppressionIsActive(): Boolean {
        if (!pasteSuppressing) return false
        if (pasteSuppressDeadlineMillis - nowEpochMilliseconds() > 0) return true

        resetPasteInjectionSequence()
        pasteSuppressing = false
        return false
    }

    override fun nativeKeyPressed(nativeEvent: NativeKeyEvent) {
        if (!editShortcutKeysMode) {
            // Ignore our injected paste in the shortcut recognizer, but never consume
            // it from the foreground application. Only the complete configured key-down
            // sequence is treated as synthetic; a held recall-key repeat remains exclusive.
            when (classifyPasteInjectionPress(nativeEvent)) {
                PasteInjectionEvent.SYNTHETIC -> return
                PasteInjectionEvent.PENDING -> {
                    if (nativeEvent.keyCode in consumedPressedKeyCodes) {
                        nativeInputEventSuppressor.suppress(nativeEvent)
                    }
                    return
                }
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
            PasteInjectionEvent.PENDING -> {
                // A physical release can arrive while the native focus hand-off is waiting
                // to inject Cmd/Ctrl+V. Finish its exclusive latch without ending injection
                // suppression; the synthetic paste is still pending.
                if (consumedPressedKeyCodes.remove(nativeEvent.keyCode)) {
                    nativeInputEventSuppressor.suppress(nativeEvent)
                }
                return
            }
            PasteInjectionEvent.INACTIVE -> Unit
        }

        if (consumedPressedKeyCodes.remove(nativeEvent.keyCode)) {
            nativeInputEventSuppressor.suppress(nativeEvent)
        }
    }

    private enum class PasteInjectionEvent {
        INACTIVE,
        PENDING,
        SYNTHETIC,
    }
}
