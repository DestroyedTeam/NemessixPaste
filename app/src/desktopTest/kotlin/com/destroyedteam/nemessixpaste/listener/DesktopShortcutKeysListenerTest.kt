package com.destroyedteam.nemessixpaste.listener

import com.destroyedteam.nemessixpaste.platform.Platform
import com.destroyedteam.nemessixpaste.platform.macos.decodeLiveModifierFamilyMask
import com.github.kwhat.jnativehook.NativeInputEvent
import com.github.kwhat.jnativehook.keyboard.NativeKeyEvent
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration

class DesktopShortcutKeysListenerTest {

    @Test
    fun `portal mode never dispatches an XWayland duplicate chord but still records edits`() {
        val shortcutKeys = RecordingShortcutKeys(suppress = true)
        val suppressor = RecordingSuppressor()
        val listener =
            DesktopShortcutKeysListener(
                platform = Platform(Platform.LINUX, "arm64", 64, "13"),
                shortcutKeys = shortcutKeys,
                nativeInputEventSuppressor = suppressor,
                portalShortcuts = true,
            )
        listener.nativeKeyPressed(vEvent(NativeKeyEvent.NATIVE_KEY_PRESSED))
        listener.nativeKeyReleased(vEvent(NativeKeyEvent.NATIVE_KEY_RELEASED))
        assertEquals(0, shortcutKeys.acceptCount)
        assertTrue(suppressor.eventIds.isEmpty())
        listener.editShortcutKeysMode = true
        listener.nativeKeyPressed(vEvent(NativeKeyEvent.NATIVE_KEY_PRESSED))
        assertTrue(listener.currentKeys.isNotEmpty())
        assertEquals(0, shortcutKeys.acceptCount)
    }

    @Test
    fun `exclusive hotkey suppresses press repeats and clears latch on release on macos without swallowing keyup`() {
        val shortcutKeys = RecordingShortcutKeys(suppress = true)
        val suppressor = RecordingSuppressor()
        val listener = listener(shortcutKeys, suppressor)

        listener.nativeKeyPressed(vEvent(NativeKeyEvent.NATIVE_KEY_PRESSED))
        listener.nativeKeyPressed(vEvent(NativeKeyEvent.NATIVE_KEY_PRESSED))
        listener.nativeKeyReleased(vEvent(NativeKeyEvent.NATIVE_KEY_RELEASED))

        assertEquals(1, shortcutKeys.acceptCount)
        assertEquals(
            listOf(
                NativeKeyEvent.NATIVE_KEY_PRESSED,
                NativeKeyEvent.NATIVE_KEY_PRESSED,
            ),
            suppressor.eventIds,
        )

        listener.nativeKeyPressed(vEvent(NativeKeyEvent.NATIVE_KEY_PRESSED))
        assertEquals(2, shortcutKeys.acceptCount, "release must clear the repeat latch")
    }

    @Test
    fun `exclusive hotkey suppresses press repeats and clears latch on release on windows without swallowing keyup`() {
        val shortcutKeys = RecordingShortcutKeys(suppress = true)
        val suppressor = RecordingSuppressor()
        var maskKeyCount = 0
        val listener =
            DesktopShortcutKeysListener(
                platform = Platform(Platform.WINDOWS, "amd64", 64, "11"),
                shortcutKeys = shortcutKeys,
                nativeInputEventSuppressor = suppressor,
                onWindowsModifierChordConsumed = { maskKeyCount++ },
            )

        val winShiftSpaceDown =
            keyEvent(
                id = NativeKeyEvent.NATIVE_KEY_PRESSED,
                modifiers = NativeKeyEvent.META_L_MASK or NativeKeyEvent.SHIFT_L_MASK,
                rawCode = 0x20,
                keyCode = NativeKeyEvent.VC_SPACE,
            )
        val winShiftSpaceUp =
            keyEvent(
                id = NativeKeyEvent.NATIVE_KEY_RELEASED,
                modifiers = NativeKeyEvent.META_L_MASK or NativeKeyEvent.SHIFT_L_MASK,
                rawCode = 0x20,
                keyCode = NativeKeyEvent.VC_SPACE,
            )

        listener.nativeKeyPressed(winShiftSpaceDown)
        listener.nativeKeyPressed(winShiftSpaceDown)
        listener.nativeKeyReleased(winShiftSpaceUp)

        assertEquals(1, shortcutKeys.acceptCount)
        assertEquals(1, maskKeyCount)
        assertEquals(
            listOf(
                NativeKeyEvent.NATIVE_KEY_PRESSED,
                NativeKeyEvent.NATIVE_KEY_PRESSED,
            ),
            suppressor.eventIds,
            "Windows WH_KEYBOARD_LL must suppress KeyDown + repeats but let KeyUp propagate so GetAsyncKeyState resets",
        )

        listener.nativeKeyPressed(winShiftSpaceDown)
        assertEquals(2, shortcutKeys.acceptCount, "release must clear the repeat latch on Windows")
    }

    @Test
    fun `exclusive hotkey suppresses press repeats and release on linux`() {
        val shortcutKeys = RecordingShortcutKeys(suppress = true)
        val suppressor = RecordingSuppressor()
        val listener =
            DesktopShortcutKeysListener(
                platform = Platform(Platform.LINUX, "amd64", 64, "13"),
                shortcutKeys = shortcutKeys,
                nativeInputEventSuppressor = suppressor,
            )

        listener.nativeKeyPressed(vEvent(NativeKeyEvent.NATIVE_KEY_PRESSED))
        listener.nativeKeyPressed(vEvent(NativeKeyEvent.NATIVE_KEY_PRESSED))
        listener.nativeKeyReleased(vEvent(NativeKeyEvent.NATIVE_KEY_RELEASED))

        assertEquals(1, shortcutKeys.acceptCount)
        assertEquals(
            listOf(
                NativeKeyEvent.NATIVE_KEY_PRESSED,
                NativeKeyEvent.NATIVE_KEY_PRESSED,
                NativeKeyEvent.NATIVE_KEY_RELEASED,
            ),
            suppressor.eventIds,
        )
    }

    @Test
    fun `ordinary native event is neither latched nor suppressed`() {
        val shortcutKeys = RecordingShortcutKeys(suppress = false)
        val suppressor = RecordingSuppressor()
        val listener = listener(shortcutKeys, suppressor)

        listener.nativeKeyPressed(vEvent(NativeKeyEvent.NATIVE_KEY_PRESSED))
        listener.nativeKeyPressed(vEvent(NativeKeyEvent.NATIVE_KEY_PRESSED))
        listener.nativeKeyReleased(vEvent(NativeKeyEvent.NATIVE_KEY_RELEASED))

        assertEquals(2, shortcutKeys.acceptCount)
        assertTrue(suppressor.eventIds.isEmpty())
    }

    @Test
    fun `paste injection suppression keeps synthetic Command V propagating`() {
        val shortcutKeys = RecordingShortcutKeys(suppress = true)
        val suppressor = RecordingSuppressor()
        val listener = listener(shortcutKeys, suppressor)

        listener.beginPasteSuppression(Duration.parse("500ms"))
        pressSyntheticPaste(listener)
        listener.nativeKeyReleased(
            vEvent(
                id = NativeKeyEvent.NATIVE_KEY_RELEASED,
                modifiers = 0,
            ),
        )

        assertEquals(0, shortcutKeys.acceptCount)
        assertTrue(suppressor.eventIds.isEmpty())

        listener.nativeKeyPressed(vEvent(NativeKeyEvent.NATIVE_KEY_PRESSED))
        assertEquals(1, shortcutKeys.acceptCount)
        assertEquals(listOf(NativeKeyEvent.NATIVE_KEY_PRESSED), suppressor.eventIds)
    }

    @Test
    fun `held recall key does not consume overlapping synthetic paste`() {
        val shortcutKeys = RecordingShortcutKeys(suppress = true)
        val suppressor = RecordingSuppressor()
        val listener = listener(shortcutKeys, suppressor)

        listener.nativeKeyPressed(vEvent(NativeKeyEvent.NATIVE_KEY_PRESSED))
        listener.beginPasteSuppression(Duration.parse("500ms"))

        pressSyntheticPaste(listener)
        listener.nativeKeyReleased(
            vEvent(
                id = NativeKeyEvent.NATIVE_KEY_RELEASED,
                modifiers = 0,
            ),
        )

        assertEquals(1, shortcutKeys.acceptCount)
        assertEquals(
            listOf(NativeKeyEvent.NATIVE_KEY_PRESSED),
            suppressor.eventIds,
            "synthetic V down and V up must both propagate",
        )

        listener.nativeKeyReleased(vEvent(NativeKeyEvent.NATIVE_KEY_RELEASED))
        listener.nativeKeyPressed(vEvent(NativeKeyEvent.NATIVE_KEY_PRESSED))
        assertEquals(
            2,
            shortcutKeys.acceptCount,
            "the later physical V release must finish the exclusive latch so a subsequent press dispatches",
        )
        assertEquals(
            listOf(NativeKeyEvent.NATIVE_KEY_PRESSED, NativeKeyEvent.NATIVE_KEY_PRESSED),
            suppressor.eventIds,
            "macOS lets KeyUp propagate to avoid sticking V in HID state while suppressing both KeyDown presses",
        )
    }

    @Test
    fun `physical repeat remains consumed while synthetic paste is pending`() {
        val shortcutKeys = RecordingShortcutKeys(suppress = true)
        val suppressor = RecordingSuppressor()
        val listener = listener(shortcutKeys, suppressor)

        listener.nativeKeyPressed(vEvent(NativeKeyEvent.NATIVE_KEY_PRESSED))
        listener.beginPasteSuppression(Duration.parse("500ms"))
        listener.nativeKeyPressed(
            vEvent(
                id = NativeKeyEvent.NATIVE_KEY_PRESSED,
                modifiers = NativeKeyEvent.META_MASK,
            ),
        )

        assertEquals(1, shortcutKeys.acceptCount)
        assertEquals(
            listOf(NativeKeyEvent.NATIVE_KEY_PRESSED, NativeKeyEvent.NATIVE_KEY_PRESSED),
            suppressor.eventIds,
        )

        pressSyntheticPaste(listener)
        listener.nativeKeyReleased(
            vEvent(
                id = NativeKeyEvent.NATIVE_KEY_RELEASED,
                modifiers = 0,
            ),
        )

        assertEquals(2, suppressor.eventIds.size, "synthetic paste must not be consumed")
    }

    @Test
    fun `physical release during native handoff does not cancel pending paste suppression`() {
        val shortcutKeys = RecordingShortcutKeys(suppress = true)
        val suppressor = RecordingSuppressor()
        val listener = listener(shortcutKeys, suppressor)

        listener.nativeKeyPressed(vEvent(NativeKeyEvent.NATIVE_KEY_PRESSED))
        listener.beginPasteSuppression(Duration.parse("500ms"))
        listener.nativeKeyReleased(vEvent(NativeKeyEvent.NATIVE_KEY_RELEASED))

        pressSyntheticPaste(listener)
        listener.nativeKeyReleased(
            vEvent(
                id = NativeKeyEvent.NATIVE_KEY_RELEASED,
                modifiers = 0,
            ),
        )

        assertEquals(1, shortcutKeys.acceptCount)
        assertEquals(
            listOf(NativeKeyEvent.NATIVE_KEY_PRESSED),
            suppressor.eventIds,
            "only the original physical press may be consumed on macOS",
        )

        listener.nativeKeyPressed(vEvent(NativeKeyEvent.NATIVE_KEY_PRESSED))
        assertEquals(2, shortcutKeys.acceptCount, "synthetic release must end pending suppression")
    }

    @Test
    fun `modifier-first synthetic release keeps suppression until V is released`() {
        val shortcutKeys = RecordingShortcutKeys(suppress = true)
        val suppressor = RecordingSuppressor()
        val listener = listener(shortcutKeys, suppressor)

        listener.nativeKeyPressed(vEvent(NativeKeyEvent.NATIVE_KEY_PRESSED))
        listener.beginPasteSuppression(Duration.parse("500ms"))
        pressSyntheticPaste(listener)
        listener.nativeKeyReleased(
            keyEvent(
                id = NativeKeyEvent.NATIVE_KEY_RELEASED,
                modifiers = 0,
                rawCode = MacKeyboardKeys.COMMAND.rawCode,
                keyCode = NativeKeyEvent.VC_META,
            ),
        )

        listener.nativeKeyPressed(vEvent(NativeKeyEvent.NATIVE_KEY_PRESSED))
        assertEquals(1, shortcutKeys.acceptCount, "a modifier release must not end injection suppression")
        assertEquals(
            listOf(NativeKeyEvent.NATIVE_KEY_PRESSED, NativeKeyEvent.NATIVE_KEY_PRESSED),
            suppressor.eventIds,
            "the overlapping physical repeat remains consumed",
        )

        listener.nativeKeyReleased(
            vEvent(
                id = NativeKeyEvent.NATIVE_KEY_RELEASED,
                modifiers = 0,
            ),
        )
        listener.nativeKeyReleased(vEvent(NativeKeyEvent.NATIVE_KEY_RELEASED))
        listener.nativeKeyPressed(vEvent(NativeKeyEvent.NATIVE_KEY_PRESSED))
        assertEquals(2, shortcutKeys.acceptCount, "the synthetic V release must end injection suppression")
    }

    @Test
    fun `pending paste lets a Shift-started recall reach the shortcut recognizer`() {
        val shortcutKeys = RecallRecordingShortcutKeys()
        val suppressor = RecordingSuppressor()
        val listener = listener(shortcutKeys, suppressor)

        listener.beginPasteSuppression(Duration.parse("500ms"))
        pressRecallPaste(listener, includeShiftPress = true)

        assertEquals(1, shortcutKeys.recallCount)
        assertEquals(
            listOf(NativeKeyEvent.NATIVE_KEY_PRESSED),
            suppressor.eventIds,
            "the physical recall V must remain exclusive instead of leaking Cmd+V",
        )

        listener.nativeKeyReleased(vEvent(NativeKeyEvent.NATIVE_KEY_RELEASED))
        assertEquals(
            listOf(NativeKeyEvent.NATIVE_KEY_PRESSED),
            suppressor.eventIds,
        )
    }

    @Test
    fun `pending paste lets recall dispatch when Shift was already held`() {
        val shortcutKeys = RecallRecordingShortcutKeys()
        val suppressor = RecordingSuppressor()
        val listener = listener(shortcutKeys, suppressor)

        listener.nativeKeyPressed(
            keyEvent(
                id = NativeKeyEvent.NATIVE_KEY_PRESSED,
                modifiers = NativeKeyEvent.SHIFT_MASK,
                rawCode = MacKeyboardKeys.SHIFT.rawCode,
                keyCode = NativeKeyEvent.VC_SHIFT,
            ),
        )
        listener.beginPasteSuppression(Duration.parse("500ms"))
        pressRecallPaste(listener, includeShiftPress = false)

        assertEquals(1, shortcutKeys.recallCount)
        assertEquals(listOf(NativeKeyEvent.NATIVE_KEY_PRESSED), suppressor.eventIds)
    }

    @Test
    fun `old synthetic release does not clear a newer physical recall latch`() {
        val shortcutKeys = RecallRecordingShortcutKeys()
        val suppressor = RecordingSuppressor()
        val listener = listener(shortcutKeys, suppressor)

        listener.beginPasteSuppression(Duration.parse("500ms"))
        pressSyntheticPaste(listener)
        pressRecallPaste(listener, includeShiftPress = true)

        // A's already-posted synthetic V release must complete only A's matcher. It must not
        // release B's physical recall latch, so a repeat before physical release is still suppressed.
        listener.nativeKeyReleased(
            vEvent(
                id = NativeKeyEvent.NATIVE_KEY_RELEASED,
                modifiers = 0,
            ),
        )
        listener.nativeKeyPressed(vEvent(NativeKeyEvent.NATIVE_KEY_PRESSED))
        listener.nativeKeyReleased(vEvent(NativeKeyEvent.NATIVE_KEY_RELEASED))

        assertEquals(1, shortcutKeys.recallCount)
        assertEquals(
            listOf(NativeKeyEvent.NATIVE_KEY_PRESSED, NativeKeyEvent.NATIVE_KEY_PRESSED),
            suppressor.eventIds,
        )
    }

    @Test
    fun `stale suppression token cannot abort the current matcher`() {
        val shortcutKeys = RecallRecordingShortcutKeys()
        val suppressor = RecordingSuppressor()
        val listener = listener(shortcutKeys, suppressor)

        val stale = listener.beginPasteSuppression(Duration.parse("500ms"))
        val current = listener.beginPasteSuppression(Duration.parse("500ms"))
        listener.abortPasteSuppression(stale)
        pressSyntheticPaste(listener)
        listener.nativeKeyReleased(vEvent(NativeKeyEvent.NATIVE_KEY_RELEASED, modifiers = 0))

        assertEquals(0, shortcutKeys.recallCount)
        assertTrue(suppressor.eventIds.isEmpty())

        listener.abortPasteSuppression(current)
        pressRecallPaste(listener, includeShiftPress = true)
        assertEquals(1, shortcutKeys.recallCount)
    }

    @Test
    fun `suppression completion waits for its own synthetic primary release`() =
        runBlocking {
            val shortcutKeys = RecallRecordingShortcutKeys()
            val listener = listener(shortcutKeys, RecordingSuppressor())
            val first = listener.beginPasteSuppression(Duration.parse("500ms"))

            var second: PasteSuppressionToken? = null
            val advance =
                async {
                    if (listener.awaitPasteSuppressionCompletion(first, Duration.parse("500ms"))) {
                        second = listener.beginPasteSuppression(Duration.parse("500ms"))
                    }
                }
            yield()
            assertFalse(advance.isCompleted)
            assertEquals(null, second, "item B cannot replace A's matcher before A release ack")

            pressSyntheticPaste(listener)
            assertFalse(advance.isCompleted)
            listener.nativeKeyReleased(vEvent(NativeKeyEvent.NATIVE_KEY_RELEASED, modifiers = 0))
            withTimeout(500) { advance.await() }

            assertTrue(second != null)
        }

    @Test
    fun `aborting the owning suppression token fails its pending completion immediately`() =
        runBlocking {
            val listener = listener(RecallRecordingShortcutKeys(), RecordingSuppressor())
            val token = listener.beginPasteSuppression(Duration.parse("500ms"))
            listener.abortPasteSuppression(token)

            assertFalse(
                listener.awaitPasteSuppressionCompletion(token, Duration.parse("500ms")),
            )
        }

    @Test
    fun `synthetic Command V with single-side META_L_MASK or META_R_MASK is recognized as synthetic`() {
        for (singleSideMeta in listOf(NativeKeyEvent.META_L_MASK, NativeKeyEvent.META_R_MASK)) {
            val shortcutKeys = RecordingShortcutKeys(suppress = true)
            val suppressor = RecordingSuppressor()
            val listener = listener(shortcutKeys, suppressor)

            val token = listener.beginPasteSuppression(Duration.parse("500ms"))
            listener.nativeKeyPressed(
                keyEvent(
                    id = NativeKeyEvent.NATIVE_KEY_PRESSED,
                    modifiers = singleSideMeta,
                    rawCode = MacKeyboardKeys.COMMAND.rawCode,
                    keyCode = NativeKeyEvent.VC_META,
                ),
            )
            listener.nativeKeyPressed(
                vEvent(
                    id = NativeKeyEvent.NATIVE_KEY_PRESSED,
                    modifiers = singleSideMeta,
                ),
            )
            listener.nativeKeyReleased(
                vEvent(
                    id = NativeKeyEvent.NATIVE_KEY_RELEASED,
                    modifiers = 0,
                ),
            )

            assertEquals(0, shortcutKeys.acceptCount, "synthetic Cmd+V ($singleSideMeta) must not reach eventConsumer")
            assertTrue(suppressor.eventIds.isEmpty(), "synthetic Cmd+V ($singleSideMeta) must not be suppressed")
            assertTrue(
                runBlocking { listener.awaitPasteSuppressionCompletion(token, Duration.parse("50ms")) },
                "synthetic V release must complete suppression token",
            )
        }
    }

    @Test
    fun `stuck libuiohook SHIFT_L_MASK does not let show_search hijack physical Command V`() {
        val shortcutKeys = RecallRecordingShortcutKeys()
        val suppressor = RecordingSuppressor()
        // Live WindowServer reports only Command held (physical Shift is NOT held).
        val listener =
            listener(
                shortcutKeys = shortcutKeys,
                suppressor = suppressor,
                liveMacModifierFamilyMask = { DesktopShortcutKeysListener.MODIFIER_FAMILY_META },
            )

        listener.nativeKeyPressed(
            vEvent(
                id = NativeKeyEvent.NATIVE_KEY_PRESSED,
                modifiers = NativeKeyEvent.SHIFT_L_MASK or NativeKeyEvent.META_L_MASK,
            ),
        )

        assertEquals(0, shortcutKeys.recallCount, "stale SHIFT_L_MASK must be stripped before shortcut matching")
        assertTrue(suppressor.eventIds.isEmpty(), "physical Cmd+V must never be swallowed by show_search")
    }

    @Test
    fun `stuck libuiohook SHIFT_L_MASK on synthetic Command V stays suppressed and never reopens search`() {
        val shortcutKeys = RecallRecordingShortcutKeys()
        val suppressor = RecordingSuppressor()
        // WindowServer reports no physical Shift held (0 or META only).
        var liveMask = DesktopShortcutKeysListener.MODIFIER_FAMILY_META
        val listener =
            listener(
                shortcutKeys = shortcutKeys,
                suppressor = suppressor,
                liveMacModifierFamilyMask = { liveMask },
            )

        val token = listener.beginPasteSuppression(Duration.parse("500ms"))
        val stuckModifiers = NativeKeyEvent.SHIFT_L_MASK or NativeKeyEvent.META_L_MASK
        listener.nativeKeyPressed(
            keyEvent(
                id = NativeKeyEvent.NATIVE_KEY_PRESSED,
                modifiers = stuckModifiers,
                rawCode = MacKeyboardKeys.COMMAND.rawCode,
                keyCode = NativeKeyEvent.VC_META,
            ),
        )
        listener.nativeKeyPressed(
            vEvent(
                id = NativeKeyEvent.NATIVE_KEY_PRESSED,
                modifiers = stuckModifiers,
            ),
        )
        liveMask = 0
        listener.nativeKeyReleased(
            vEvent(
                id = NativeKeyEvent.NATIVE_KEY_RELEASED,
                modifiers = NativeKeyEvent.SHIFT_L_MASK,
            ),
        )

        assertEquals(0, shortcutKeys.recallCount, "synthetic Cmd+V with stuck SHIFT must not reopen SearchWindow")
        assertTrue(suppressor.eventIds.isEmpty(), "synthetic Cmd+V must reach the foreground application")
        assertTrue(
            runBlocking { listener.awaitPasteSuppressionCompletion(token, Duration.parse("50ms")) },
            "synthetic release with stuck SHIFT must still complete suppression when liveMask is 0",
        )
    }

    @Test
    fun `real physical Shift Command V triggers show_search when live WindowServer confirms Shift and Command`() {
        val shortcutKeys = RecallRecordingShortcutKeys()
        val suppressor = RecordingSuppressor()
        val listener =
            listener(
                shortcutKeys = shortcutKeys,
                suppressor = suppressor,
                liveMacModifierFamilyMask = {
                    DesktopShortcutKeysListener.MODIFIER_FAMILY_SHIFT or
                        DesktopShortcutKeysListener.MODIFIER_FAMILY_META
                },
            )

        listener.beginPasteSuppression(Duration.parse("500ms"))
        listener.nativeKeyPressed(
            keyEvent(
                id = NativeKeyEvent.NATIVE_KEY_PRESSED,
                modifiers = NativeKeyEvent.SHIFT_L_MASK,
                rawCode = MacKeyboardKeys.SHIFT.rawCode,
                keyCode = NativeKeyEvent.VC_SHIFT,
            ),
        )
        listener.nativeKeyPressed(
            keyEvent(
                id = NativeKeyEvent.NATIVE_KEY_PRESSED,
                modifiers = NativeKeyEvent.SHIFT_L_MASK or NativeKeyEvent.META_L_MASK,
                rawCode = MacKeyboardKeys.COMMAND.rawCode,
                keyCode = NativeKeyEvent.VC_META,
            ),
        )
        listener.nativeKeyPressed(
            vEvent(
                id = NativeKeyEvent.NATIVE_KEY_PRESSED,
                modifiers = NativeKeyEvent.SHIFT_L_MASK or NativeKeyEvent.META_L_MASK,
            ),
        )

        assertEquals(1, shortcutKeys.recallCount, "genuine physical Shift+Cmd+V must trigger show_search")
        assertEquals(listOf(NativeKeyEvent.NATIVE_KEY_PRESSED), suppressor.eventIds)
    }

    @Test
    fun `overrideKeyCodes suppresses Android Emulator synthetic Control V with single-side CTRL_L_MASK`() {
        val shortcutKeys = RecordingShortcutKeys(suppress = true)
        val suppressor = RecordingSuppressor()
        val listener = listener(shortcutKeys, suppressor)

        val token =
            listener.beginPasteSuppression(
                timeout = Duration.parse("500ms"),
                overrideKeyCodes = listOf(NativeKeyEvent.VC_CONTROL, NativeKeyEvent.VC_V),
            )
        listener.nativeKeyPressed(
            keyEvent(
                id = NativeKeyEvent.NATIVE_KEY_PRESSED,
                modifiers = NativeKeyEvent.CTRL_L_MASK,
                rawCode = MacKeyboardKeys.CTRL.rawCode,
                keyCode = NativeKeyEvent.VC_CONTROL,
            ),
        )
        listener.nativeKeyPressed(
            vEvent(
                id = NativeKeyEvent.NATIVE_KEY_PRESSED,
                modifiers = NativeKeyEvent.CTRL_L_MASK,
            ),
        )
        listener.nativeKeyReleased(
            vEvent(
                id = NativeKeyEvent.NATIVE_KEY_RELEASED,
                modifiers = 0,
            ),
        )

        assertEquals(0, shortcutKeys.acceptCount, "synthetic Android Emulator Ctrl+V must bypass eventConsumer")
        assertTrue(suppressor.eventIds.isEmpty())
        assertTrue(runBlocking { listener.awaitPasteSuppressionCompletion(token, Duration.parse("50ms")) })
    }

    @Test
    fun `decodeLiveModifierFamilyMask maps Swift ABI bits to listener modifier families and drops lock bits`() {
        val swiftShiftAndCmdAndLocks = (1 shl 0) or (1 shl 3) or (1 shl 4) or (1 shl 5) or (1 shl 6)
        assertEquals(
            DesktopShortcutKeysListener.MODIFIER_FAMILY_SHIFT or DesktopShortcutKeysListener.MODIFIER_FAMILY_META,
            decodeLiveModifierFamilyMask(swiftShiftAndCmdAndLocks),
        )
        assertEquals(
            DesktopShortcutKeysListener.MODIFIER_FAMILY_CTRL or DesktopShortcutKeysListener.MODIFIER_FAMILY_ALT,
            decodeLiveModifierFamilyMask((1 shl 1) or (1 shl 2)),
        )
        assertEquals(0, decodeLiveModifierFamilyMask((1 shl 4) or (1 shl 5) or (1 shl 6)))
    }

    @Test
    fun `macos privateState synthetic Command V with liveMask zero completes even when V keyUp carries modifiers`() {
        for (releaseModifiers in listOf(
            NativeKeyEvent.META_L_MASK,
            NativeKeyEvent.SHIFT_L_MASK or NativeKeyEvent.META_L_MASK,
        )) {
            val shortcutKeys = RecallRecordingShortcutKeys()
            val suppressor = RecordingSuppressor()
            val listener =
                listener(
                    shortcutKeys = shortcutKeys,
                    suppressor = suppressor,
                    liveMacModifierFamilyMask = { 0 },
                )

            val token = listener.beginPasteSuppression(Duration.parse("500ms"))
            listener.nativeKeyPressed(
                keyEvent(
                    id = NativeKeyEvent.NATIVE_KEY_PRESSED,
                    modifiers = NativeKeyEvent.SHIFT_L_MASK or NativeKeyEvent.META_L_MASK,
                    rawCode = MacKeyboardKeys.COMMAND.rawCode,
                    keyCode = NativeKeyEvent.VC_META,
                ),
            )
            listener.nativeKeyPressed(
                vEvent(
                    id = NativeKeyEvent.NATIVE_KEY_PRESSED,
                    modifiers = NativeKeyEvent.SHIFT_L_MASK or NativeKeyEvent.META_L_MASK,
                ),
            )
            // V keyUp posted before Cmd keyUp still carries META_L_MASK (and optional stuck SHIFT_L_MASK).
            listener.nativeKeyReleased(
                vEvent(
                    id = NativeKeyEvent.NATIVE_KEY_RELEASED,
                    modifiers = releaseModifiers,
                ),
            )

            assertEquals(0, shortcutKeys.recallCount, "privateState synthetic Cmd+V must not trigger show_search")
            assertTrue(suppressor.eventIds.isEmpty(), "privateState synthetic Cmd+V must propagate to foreground app")
            assertTrue(
                runBlocking { listener.awaitPasteSuppressionCompletion(token, Duration.parse("50ms")) },
                "synthetic V release with modifiers=$releaseModifiers must complete suppression when liveMask is 0",
            )
        }
    }

    @Test
    fun `third-party privateState hotkeys with liveMask zero are preserved and dispatch shortcuts`() {
        val receivedModifiers = mutableListOf<Int>()
        val shortcutKeys =
            object : ShortcutKeys {
                override val shortcutKeysCore: StateFlow<ShortcutKeysCore> =
                    MutableStateFlow(
                        ShortcutKeysCore(
                            eventConsumer =
                                EventConsumer { event ->
                                    event as NativeKeyEvent
                                    receivedModifiers += event.modifiers
                                    event.keyCode == NativeKeyEvent.VC_V &&
                                        event.modifiers and NativeKeyEvent.META_MASK != 0 &&
                                        (
                                            event.modifiers and NativeKeyEvent.SHIFT_MASK != 0 ||
                                                event.modifiers and NativeKeyEvent.CTRL_MASK != 0
                                        )
                                },
                            keys =
                                mapOf(
                                    DesktopShortcutKeys.PASTE to
                                        listOf(MacKeyboardKeys.COMMAND, MacKeyboardKeys.V),
                                ),
                        ),
                    )

                override fun update(
                    keyName: String,
                    keys: List<KeyboardKey>,
                ) = Unit
            }
        val suppressor = RecordingSuppressor()
        val listener =
            listener(
                shortcutKeys = shortcutKeys,
                suppressor = suppressor,
                liveMacModifierFamilyMask = { 0 },
            )

        val shiftCmdV = NativeKeyEvent.SHIFT_L_MASK or NativeKeyEvent.META_L_MASK
        listener.nativeKeyPressed(vEvent(NativeKeyEvent.NATIVE_KEY_PRESSED, modifiers = shiftCmdV))
        listener.nativeKeyReleased(vEvent(NativeKeyEvent.NATIVE_KEY_RELEASED, modifiers = 0))

        val ctrlCmdV = NativeKeyEvent.CTRL_L_MASK or NativeKeyEvent.META_L_MASK
        listener.nativeKeyPressed(vEvent(NativeKeyEvent.NATIVE_KEY_PRESSED, modifiers = ctrlCmdV))
        listener.nativeKeyReleased(vEvent(NativeKeyEvent.NATIVE_KEY_RELEASED, modifiers = 0))

        assertEquals(listOf(shiftCmdV, ctrlCmdV), receivedModifiers, "liveMask == 0 must not strip privateState chords")
        assertEquals(
            listOf(NativeKeyEvent.NATIVE_KEY_PRESSED, NativeKeyEvent.NATIVE_KEY_PRESSED),
            suppressor.eventIds,
        )
    }

    @Test
    fun `plain typing and exact synthetic paste match perform zero live modifier JNA queries`() {
        var jnaCalls = 0
        val shortcutKeys = RecordingShortcutKeys(suppress = false)
        val suppressor = RecordingSuppressor()
        val listener =
            listener(
                shortcutKeys = shortcutKeys,
                suppressor = suppressor,
                liveMacModifierFamilyMask = {
                    jnaCalls += 1
                    0
                },
            )

        // Plain typing with modifiers == 0 (both normal and edit modes) must never call JNA.
        listener.nativeKeyPressed(vEvent(NativeKeyEvent.NATIVE_KEY_PRESSED, modifiers = 0))
        listener.nativeKeyReleased(vEvent(NativeKeyEvent.NATIVE_KEY_RELEASED, modifiers = 0))
        listener.editShortcutKeysMode = true
        listener.nativeKeyPressed(vEvent(NativeKeyEvent.NATIVE_KEY_PRESSED, modifiers = 0))
        listener.editShortcutKeysMode = false

        // Exact synthetic Cmd+V press and clean release (modifiers == 0) must never call JNA.
        val token = listener.beginPasteSuppression(Duration.parse("500ms"))
        listener.nativeKeyPressed(
            keyEvent(
                id = NativeKeyEvent.NATIVE_KEY_PRESSED,
                modifiers = NativeKeyEvent.META_L_MASK,
                rawCode = MacKeyboardKeys.COMMAND.rawCode,
                keyCode = NativeKeyEvent.VC_META,
            ),
        )
        listener.nativeKeyPressed(
            vEvent(
                id = NativeKeyEvent.NATIVE_KEY_PRESSED,
                modifiers = NativeKeyEvent.META_L_MASK,
            ),
        )
        listener.nativeKeyReleased(
            vEvent(
                id = NativeKeyEvent.NATIVE_KEY_RELEASED,
                modifiers = 0,
            ),
        )

        // Mismatched plain key during active suppression must also skip JNA.
        listener.beginPasteSuppression(Duration.parse("500ms"))
        listener.nativeKeyPressed(vEvent(NativeKeyEvent.NATIVE_KEY_PRESSED, modifiers = 0))

        assertTrue(runBlocking { listener.awaitPasteSuppressionCompletion(token, Duration.parse("50ms")) })
        assertEquals(0, jnaCalls, "plain typing and exact synthetic paste must make zero live-mask JNA calls")
    }

    @Test
    fun `editShortcutKeysMode strips stuck SHIFT when liveMask is non-zero but preserves privateState when zero`() {
        var liveMask: Int? = DesktopShortcutKeysListener.MODIFIER_FAMILY_META
        val listener =
            listener(
                shortcutKeys = RecordingShortcutKeys(suppress = false),
                suppressor = RecordingSuppressor(),
                liveMacModifierFamilyMask = { liveMask },
            )
        listener.editShortcutKeysMode = true

        // Stuck SHIFT_L_MASK while hardware only holds Command must record [COMMAND, V].
        listener.nativeKeyPressed(
            vEvent(
                id = NativeKeyEvent.NATIVE_KEY_PRESSED,
                modifiers = NativeKeyEvent.SHIFT_L_MASK or NativeKeyEvent.META_L_MASK,
            ),
        )
        assertEquals(
            listOf(MacKeyboardKeys.COMMAND, MacKeyboardKeys.V),
            listener.currentKeys.toList(),
            "stuck SHIFT_L_MASK must be stripped when recording shortcuts",
        )

        // Third-party .privateState Shift+Cmd+V (liveMask == 0) must keep SHIFT intact.
        liveMask = 0
        listener.nativeKeyPressed(
            vEvent(
                id = NativeKeyEvent.NATIVE_KEY_PRESSED,
                modifiers = NativeKeyEvent.SHIFT_L_MASK or NativeKeyEvent.META_L_MASK,
            ),
        )
        assertEquals(
            listOf(MacKeyboardKeys.SHIFT, MacKeyboardKeys.COMMAND, MacKeyboardKeys.V),
            listener.currentKeys.toList(),
            "liveMask == 0 must preserve privateState Shift+Cmd+V when recording shortcuts",
        )
    }

    @Test
    fun `windows consumed Win or Alt shortcut sends menu mask key once and ignores repeats and Ctrl chords`() {
        val shortcutKeys = RecordingShortcutKeys(suppress = true)
        val suppressor = RecordingSuppressor()
        var maskKeyCount = 0
        val listener =
            DesktopShortcutKeysListener(
                platform = Platform(Platform.WINDOWS, "amd64", 64, "11"),
                shortcutKeys = shortcutKeys,
                nativeInputEventSuppressor = suppressor,
                onWindowsModifierChordConsumed = { maskKeyCount++ },
            )

        // Win+Shift+Space initial press triggers mask key once; auto-repeat does not re-trigger.
        val winShiftSpace =
            keyEvent(
                id = NativeKeyEvent.NATIVE_KEY_PRESSED,
                modifiers = NativeKeyEvent.META_L_MASK or NativeKeyEvent.SHIFT_L_MASK,
                rawCode = 0x20,
                keyCode = NativeKeyEvent.VC_SPACE,
            )
        listener.nativeKeyPressed(winShiftSpace)
        listener.nativeKeyPressed(winShiftSpace)
        listener.nativeKeyReleased(
            keyEvent(
                id = NativeKeyEvent.NATIVE_KEY_RELEASED,
                modifiers = NativeKeyEvent.META_L_MASK or NativeKeyEvent.SHIFT_L_MASK,
                rawCode = 0x20,
                keyCode = NativeKeyEvent.VC_SPACE,
            ),
        )
        assertEquals(1, maskKeyCount)

        // Alt+Shift+Space also disarms menu-bar focus steal.
        listener.nativeKeyPressed(
            keyEvent(
                id = NativeKeyEvent.NATIVE_KEY_PRESSED,
                modifiers = NativeKeyEvent.ALT_L_MASK or NativeKeyEvent.SHIFT_L_MASK,
                rawCode = 0x20,
                keyCode = NativeKeyEvent.VC_SPACE,
            ),
        )
        listener.nativeKeyReleased(
            keyEvent(
                id = NativeKeyEvent.NATIVE_KEY_RELEASED,
                modifiers = 0,
                rawCode = 0x20,
                keyCode = NativeKeyEvent.VC_SPACE,
            ),
        )
        assertEquals(2, maskKeyCount)

        // Ctrl+Shift+V needs no Start/Alt menu mask key.
        listener.nativeKeyPressed(
            vEvent(
                id = NativeKeyEvent.NATIVE_KEY_PRESSED,
                modifiers = NativeKeyEvent.CTRL_L_MASK or NativeKeyEvent.SHIFT_L_MASK,
            ),
        )
        listener.nativeKeyReleased(vEvent(id = NativeKeyEvent.NATIVE_KEY_RELEASED, modifiers = 0))
        assertEquals(2, maskKeyCount)
    }

    @Test
    fun `macos consumed Cmd shortcut never invokes windows menu mask key`() {
        val shortcutKeys = RecordingShortcutKeys(suppress = true)
        val suppressor = RecordingSuppressor()
        var maskKeyCount = 0
        val listener =
            DesktopShortcutKeysListener(
                platform = Platform(Platform.MACOS, "arm64", 64, "15"),
                shortcutKeys = shortcutKeys,
                nativeInputEventSuppressor = suppressor,
                onWindowsModifierChordConsumed = { maskKeyCount++ },
            )

        listener.nativeKeyPressed(vEvent(NativeKeyEvent.NATIVE_KEY_PRESSED))
        listener.nativeKeyReleased(vEvent(NativeKeyEvent.NATIVE_KEY_RELEASED))
        assertEquals(0, maskKeyCount)
    }

    private fun pressSyntheticPaste(listener: DesktopShortcutKeysListener) {
        listener.nativeKeyPressed(
            keyEvent(
                id = NativeKeyEvent.NATIVE_KEY_PRESSED,
                modifiers = NativeKeyEvent.META_MASK,
                rawCode = MacKeyboardKeys.COMMAND.rawCode,
                keyCode = NativeKeyEvent.VC_META,
            ),
        )
        listener.nativeKeyPressed(
            vEvent(
                id = NativeKeyEvent.NATIVE_KEY_PRESSED,
                modifiers = NativeKeyEvent.META_MASK,
            ),
        )
    }

    private fun pressRecallPaste(
        listener: DesktopShortcutKeysListener,
        includeShiftPress: Boolean,
    ) {
        val recallModifiers = NativeKeyEvent.SHIFT_MASK or NativeKeyEvent.META_MASK
        if (includeShiftPress) {
            listener.nativeKeyPressed(
                keyEvent(
                    id = NativeKeyEvent.NATIVE_KEY_PRESSED,
                    modifiers = NativeKeyEvent.SHIFT_MASK,
                    rawCode = MacKeyboardKeys.SHIFT.rawCode,
                    keyCode = NativeKeyEvent.VC_SHIFT,
                ),
            )
        }
        listener.nativeKeyPressed(
            keyEvent(
                id = NativeKeyEvent.NATIVE_KEY_PRESSED,
                modifiers = recallModifiers,
                rawCode = MacKeyboardKeys.COMMAND.rawCode,
                keyCode = NativeKeyEvent.VC_META,
            ),
        )
        listener.nativeKeyPressed(
            vEvent(
                id = NativeKeyEvent.NATIVE_KEY_PRESSED,
                modifiers = recallModifiers,
            ),
        )
    }

    private fun listener(
        shortcutKeys: ShortcutKeys,
        suppressor: NativeInputEventSuppressor,
        liveMacModifierFamilyMask: (() -> Int?)? = null,
    ): DesktopShortcutKeysListener =
        DesktopShortcutKeysListener(
            platform = Platform(Platform.MACOS, "arm64", 64, "15"),
            shortcutKeys = shortcutKeys,
            nativeInputEventSuppressor = suppressor,
            liveMacModifierFamilyMask = liveMacModifierFamilyMask,
        )

    private fun vEvent(
        id: Int,
        modifiers: Int = NativeKeyEvent.SHIFT_MASK or NativeKeyEvent.META_MASK,
    ): NativeKeyEvent =
        keyEvent(
            id = id,
            modifiers = modifiers,
            rawCode = MacKeyboardKeys.V.rawCode,
            keyCode = NativeKeyEvent.VC_V,
        )

    private fun keyEvent(
        id: Int,
        modifiers: Int,
        rawCode: Int,
        keyCode: Int,
    ): NativeKeyEvent =
        NativeKeyEvent(
            id,
            modifiers,
            rawCode,
            keyCode,
            NativeKeyEvent.CHAR_UNDEFINED,
            NativeKeyEvent.KEY_LOCATION_STANDARD,
        )

    private class RecordingShortcutKeys(
        suppress: Boolean,
    ) : ShortcutKeys {
        var acceptCount = 0

        override val shortcutKeysCore: StateFlow<ShortcutKeysCore> =
            MutableStateFlow(
                ShortcutKeysCore(
                    eventConsumer =
                        EventConsumer {
                            acceptCount += 1
                            suppress
                        },
                    keys =
                        mapOf(
                            DesktopShortcutKeys.PASTE to
                                listOf(
                                    MacKeyboardKeys.COMMAND,
                                    MacKeyboardKeys.V,
                                ),
                        ),
                ),
            )

        override fun update(
            keyName: String,
            keys: List<KeyboardKey>,
        ) = Unit
    }

    private class RecallRecordingShortcutKeys : ShortcutKeys {
        var recallCount = 0

        override val shortcutKeysCore: StateFlow<ShortcutKeysCore> =
            MutableStateFlow(
                ShortcutKeysCore(
                    eventConsumer =
                        EventConsumer { event ->
                            event as NativeKeyEvent
                            val isRecall =
                                event.keyCode == NativeKeyEvent.VC_V &&
                                    event.modifiers and NativeKeyEvent.SHIFT_MASK != 0 &&
                                    event.modifiers and NativeKeyEvent.META_MASK != 0
                            if (isRecall) recallCount += 1
                            isRecall
                        },
                    keys =
                        mapOf(
                            DesktopShortcutKeys.PASTE to
                                listOf(
                                    MacKeyboardKeys.COMMAND,
                                    MacKeyboardKeys.V,
                                ),
                        ),
                ),
            )

        override fun update(
            keyName: String,
            keys: List<KeyboardKey>,
        ) = Unit
    }

    private class RecordingSuppressor : NativeInputEventSuppressor {
        val eventIds = mutableListOf<Int>()

        override fun suppress(event: NativeInputEvent): Boolean {
            eventIds += event.id
            return true
        }
    }
}
