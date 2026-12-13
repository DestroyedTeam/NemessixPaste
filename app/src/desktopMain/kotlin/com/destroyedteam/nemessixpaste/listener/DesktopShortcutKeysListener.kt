package com.destroyedteam.nemessixpaste.listener

import androidx.compose.runtime.mutableStateListOf
import com.destroyedteam.nemessixpaste.platform.Platform
import com.destroyedteam.nemessixpaste.platform.macos.MacAppUtils
import com.destroyedteam.nemessixpaste.platform.windows.WindowsFocusUtils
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
    /**
     * Live hardware modifier families from `CGEventSource.flagsState(.combinedSessionState)`.
     *
     * `libuiohook` maintains a static global modifier mask on macOS that can latch (for example a
     * stuck `SHIFT` bit after a Secure Input / Keychain prompt or an app switch). The OS may also
     * report inverted or zeroed flags for synthetic events. Whenever this returns `null` (native
     * library missing, non-macOS host, or a failing call) the listener degrades to plain mask
     * comparison instead of blocking shortcuts.
     */
    private val liveMacModifierFamilyMask: (() -> Int?)? =
        if (platform.isMacos()) MacAppUtils::getCurrentModifierFamilyMask else null,
    private val onWindowsModifierChordConsumed: () -> Unit =
        if (platform.isWindows()) WindowsFocusUtils::sendMenuMaskKey else ({}),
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
        beginPasteSuppression(timeout, overrideKeyCodes = null)

    /**
     * Arms suppression for an explicit synthetic key sequence instead of the user's paste chord.
     *
     * The Android Emulator receives `Ctrl+V` (virtual key codes 59 + 9) rather than `Cmd+V`, so
     * matching the configured paste shortcut would never recognize the injected events. Null
     * keeps the configured paste shortcut, which is the behavior every other injector relies on.
     */
    override fun beginPasteSuppression(
        timeout: Duration,
        overrideKeyCodes: List<Int>?,
    ): PasteSuppressionToken =
        synchronized(pasteSuppressionLock) {
            val injectionSequence = overrideKeyCodes?.toList() ?: pasteKeys().map { it.code }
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
            if (index !in sequence.indices || nativeEvent.keyCode != sequence[index]) {
                // A new physical chord (notably Shift+Cmd+V) must be allowed to reach the shortcut
                // recognizer. Keep only an exact-event cleanup matcher for any A events in flight.
                enterPasteSuppressionCleanupMode()
                return@synchronized PasteInjectionEvent.INACTIVE
            }

            val eventMask = eventModifierFamilyMask(nativeEvent)
            val matchesSynthetic =
                matchesSyntheticModifiers(
                    eventMask = eventMask,
                    expectedMask = pasteInjectionModifierMask,
                    liveMaskProvider = ::liveModifierFamilyMask,
                )
            if (!matchesSynthetic) {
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
                isSyntheticReleaseClear(
                    eventMask = eventModifierFamilyMask(nativeEvent),
                    liveMaskProvider = ::liveModifierFamilyMask,
                )
            ) {
                activePasteSuppressionToken?.completion?.complete(true)
                resetPasteInjectionSequence()
                pasteSuppressing = false
                PasteInjectionEvent.SYNTHETIC
            } else {
                PasteInjectionEvent.INACTIVE
            }
        }

    /**
     * Checks whether [eventMask] matches [expectedMask] for an injected paste key-down.
     *
     * Normalizes left/right bits to logical families so macOS `META_L_MASK (4)` matches
     * `MODIFIER_FAMILY_META`. When `libuiohook` has latched a stale modifier bit on macOS
     * (e.g. stuck `SHIFT`), any extra family not reported by live `CGEventSource.flagsState`
     * is ignored so synthetic paste suppression is never defeated, while a real physically held
     * extra modifier (e.g. physical `Shift+Cmd+V` recall) still mismatches and dispatches.
     *
     * [liveMaskProvider] is only queried when [eventMask] carries extra modifiers beyond
     * [expectedMask], avoiding hot-path JNA IPC on exact synthetic matches.
     */
    private fun matchesSyntheticModifiers(
        eventMask: Int,
        expectedMask: Int,
        liveMaskProvider: () -> Int?,
    ): Boolean {
        if (eventMask == expectedMask) return true
        if ((eventMask and expectedMask) != expectedMask) return false
        val liveMask = liveMaskProvider() ?: return false
        val extraModifiers = eventMask and expectedMask.inv()
        return (extraModifiers and liveMask) == 0
    }

    /**
     * Synthetic primary key-up normally carries zero modifier families, but a stuck `libuiohook`
     * modifier bit on macOS can still ride along on the release event. Accept the release when
     * live `CGEventSource.flagsState` confirms none of the reported modifier families are held.
     */
    private fun isSyntheticReleaseClear(
        eventMask: Int,
        liveMaskProvider: () -> Int?,
    ): Boolean {
        if (eventMask == 0) return true
        val liveMask = liveMaskProvider() ?: return false
        return (eventMask and liveMask) == 0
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

    /** Live hardware modifier families, or `null` when the authoritative mask is unavailable. */
    private fun liveModifierFamilyMask(): Int? = if (platform.isMacos()) liveMacModifierFamilyMask?.invoke() else null

    private fun modifierMask(keyCode: Int): Int =
        when (keyCode) {
            NativeKeyEvent.VC_SHIFT -> MODIFIER_FAMILY_SHIFT
            NativeKeyEvent.VC_CONTROL -> MODIFIER_FAMILY_CTRL
            NativeKeyEvent.VC_ALT -> MODIFIER_FAMILY_ALT
            NativeKeyEvent.VC_META -> MODIFIER_FAMILY_META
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

            // Strip modifier families that libuiohook claims are held while WindowServer reports a
            // different non-zero physical modifier set (e.g. stuck SHIFT on physical Cmd+V). Skip
            // JNA completely for plain typing (eventMask == 0) and preserve liveMask == 0 so
            // third-party `.privateState` hotkeys and fast-release chords stay intact.
            val dispatchEvent = sanitizeForShortcutDispatch(nativeEvent)
            val suppressNativeEvent =
                shortcutKeys.shortcutKeysCore.value.eventConsumer
                    .accept(dispatchEvent)
            if (suppressNativeEvent) {
                consumedPressedKeyCodes.add(nativeEvent.keyCode)
                if (platform.isWindows() &&
                    (eventModifierFamilyMask(dispatchEvent) and (MODIFIER_FAMILY_META or MODIFIER_FAMILY_ALT)) != 0
                ) {
                    // Prevent Windows Shell from interpreting the subsequent Win/Alt key-up as a
                    // lone Start Menu or menu-bar activation after we consume the primary key.
                    onWindowsModifierChordConsumed()
                }
                nativeInputEventSuppressor.suppress(nativeEvent)
            }
        } else {
            val dispatchEvent = sanitizeForShortcutDispatch(nativeEvent)
            val list: MutableList<KeyboardKeyDefine> = mutableListOf()
            val combineKeys = groupKeys[true]!!
            for (value in combineKeys.values) {
                if (value.match(dispatchEvent)) {
                    list.add(value)
                }
            }

            val noCombineKeys = groupKeys[false]!!
            noCombineKeys[dispatchEvent.keyCode]?.let {
                list.add(it)
            }

            currentKeys.clear()
            currentKeys.addAll(list.sortedWith(comparator))
        }
    }

    private fun sanitizeForShortcutDispatch(nativeEvent: NativeKeyEvent): NativeKeyEvent {
        if (eventModifierFamilyMask(nativeEvent) == 0) return nativeEvent
        val liveMask = liveModifierFamilyMask()
        return if (liveMask != null && liveMask != 0) {
            sanitizeStaleModifiers(nativeEvent, liveMask)
        } else {
            nativeEvent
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

        if (consumedPressedKeyCodes.remove(nativeEvent.keyCode) && !platform.isMacos() && !platform.isWindows()) {
            // On macOS (CGEventTap) and Windows (WH_KEYBOARD_LL), swallowing KeyUp can leave the
            // primary key permanently stuck down in OS key state (kCGEventSourceStateHIDSystemState
            // / GetAsyncKeyState) while KeyDown + repeats are already blocked. Let KeyUp propagate
            // so OS key state always resets cleanly without emitting characters or retriggering.
            nativeInputEventSuppressor.suppress(nativeEvent)
        }
    }

    private enum class PasteInjectionEvent {
        INACTIVE,
        SYNTHETIC,
    }

    /**
     * Collapses JNativeHook's per-side masks onto one bit per logical modifier family.
     *
     * `META_MASK` is `META_L_MASK or META_R_MASK` (`4 or 64 = 68`), `SHIFT_MASK` is `1 or 16 = 17`,
     * and so on. A real macOS synthetic `Cmd+V` carries only `META_L_MASK` (4), so comparing raw
     * masks against `META_MASK` (68) was always false and every synthetic paste escaped
     * suppression. Comparing families still rejects genuine extra modifiers such as Shift.
     */
    internal fun eventModifierFamilyMask(nativeEvent: NativeKeyEvent): Int {
        val raw = nativeEvent.modifiers
        var families = 0
        if (raw and NativeKeyEvent.SHIFT_MASK != 0) families = families or MODIFIER_FAMILY_SHIFT
        if (raw and NativeKeyEvent.CTRL_MASK != 0) families = families or MODIFIER_FAMILY_CTRL
        if (raw and NativeKeyEvent.ALT_MASK != 0) families = families or MODIFIER_FAMILY_ALT
        if (raw and NativeKeyEvent.META_MASK != 0) families = families or MODIFIER_FAMILY_META
        return families
    }

    /**
     * Returns a new event whose modifier mask keeps only the families present in [liveMask].
     *
     * Per-side bits for a kept family are preserved (so `META_L_MASK` stays `META_L_MASK`); bits
     * for families the hardware is not holding are dropped while non-modifier bits stay intact.
     */
    internal fun sanitizeStaleModifiers(
        nativeEvent: NativeKeyEvent,
        liveMask: Int,
    ): NativeKeyEvent {
        val raw = nativeEvent.modifiers
        val nonModifierBits = raw and ALL_MODIFIER_MASK.inv()
        var keptModifiers = 0
        if (liveMask and MODIFIER_FAMILY_SHIFT != 0) {
            keptModifiers = keptModifiers or (raw and NativeKeyEvent.SHIFT_MASK)
        }
        if (liveMask and MODIFIER_FAMILY_CTRL != 0) {
            keptModifiers = keptModifiers or (raw and NativeKeyEvent.CTRL_MASK)
        }
        if (liveMask and MODIFIER_FAMILY_ALT != 0) {
            keptModifiers = keptModifiers or (raw and NativeKeyEvent.ALT_MASK)
        }
        if (liveMask and MODIFIER_FAMILY_META != 0) {
            keptModifiers = keptModifiers or (raw and NativeKeyEvent.META_MASK)
        }
        val sanitized = nonModifierBits or keptModifiers
        if (sanitized == raw) return nativeEvent
        return NativeKeyEvent(
            nativeEvent.id,
            sanitized,
            nativeEvent.rawCode,
            nativeEvent.keyCode,
            nativeEvent.keyChar,
            nativeEvent.keyLocation,
        )
    }

    internal companion object {
        // One bit per logical modifier family. Matches `MacosApi.getCurrentModifierFlags()` and
        // `decodeLiveModifierFamilyMask(...)` bit layout (bits 0..3).
        internal const val MODIFIER_FAMILY_SHIFT: Int = 1 shl 0
        internal const val MODIFIER_FAMILY_CTRL: Int = 1 shl 1
        internal const val MODIFIER_FAMILY_ALT: Int = 1 shl 2
        internal const val MODIFIER_FAMILY_META: Int = 1 shl 3

        private const val ALL_MODIFIER_MASK: Int =
            NativeKeyEvent.SHIFT_MASK or
                NativeKeyEvent.CTRL_MASK or
                NativeKeyEvent.ALT_MASK or
                NativeKeyEvent.META_MASK

        private const val PASTE_ABORT_CLEANUP_MILLIS: Long = 1_000L
    }
}
