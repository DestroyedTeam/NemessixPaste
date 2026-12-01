package com.destroyedteam.nemessixpaste.platform.linux.portal

import com.destroyedteam.nemessixpaste.notification.NotificationManager
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue
import com.destroyedteam.nemessixpaste.listener.LinuxKeyboardKeys as K

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class WaylandKeyboardPasteTest {
    private class Backend(
        initial: String = "ready",
    ) : WaylandKeyboardBackend {
        override val status = MutableStateFlow(initial)
        val events = CopyOnWriteArrayList<Pair<Int, Boolean>>()
        var authorizations = 0
        var denied = false

        override suspend fun authorize() {
            authorizations++
            if (denied) {
                status.value = "denied"
                throw PortalDeniedException(1)
            }
            status.value = "ready"
        }

        override suspend fun key(
            symbol: Int,
            pressed: Boolean,
        ) {
            events += symbol to pressed
        }

        override fun close() {
            status.value = "stopped"
        }
    }

    private val notifications = mockk<NotificationManager>(relaxed = true)
    private val ctrlV = listOf(K.CTRL, K.V)
    private val expectedChord = listOf(0xffe3 to true, 0x76 to true, 0x76 to false, 0xffe3 to false)

    @Test
    fun `first authorization never replays a stale paste or overwrites the clipboard`() =
        runTest {
            val backend = Backend("stopped")
            val service = WaylandKeyboardPaste(backend, notifications) { true }
            var preparations = 0
            assertFalse(
                service.paste(ctrlV) {
                    preparations++
                    true
                },
            )
            assertEquals(1, backend.authorizations)
            assertEquals(0, preparations)
            assertTrue(backend.events.isEmpty())
            assertTrue(
                service.paste(ctrlV) {
                    preparations++
                    true
                },
            )
            assertEquals(1, preparations)
            assertEquals(expectedChord, backend.events)
        }

    @Test
    fun `denied authorization leaves data and keys untouched`() =
        runTest {
            val backend = Backend("stopped").apply { denied = true }
            val service = WaylandKeyboardPaste(backend, notifications) { true }
            var prepared = false
            assertFalse(
                service.paste(ctrlV) {
                    prepared = true
                    true
                },
            )
            assertFalse(prepared)
            assertTrue(backend.events.isEmpty())
            assertEquals("denied", service.status.value)
        }

    @Test
    fun `failed content preparation never posts keys`() =
        runTest {
            val backend = Backend()
            val service = WaylandKeyboardPaste(backend, notifications) { error("Must not check focus") }
            assertFalse(service.paste(ctrlV) { false })
            assertTrue(backend.events.isEmpty())
        }

    @Test
    fun `focus still owned by our window never receives paste`() =
        runTest {
            val backend = Backend()
            val service = WaylandKeyboardPaste(backend, notifications) { false }
            assertFalse(service.paste(ctrlV))
            assertTrue(backend.events.isEmpty())
        }

    @Test
    fun `unusable key combinations are rejected before changing content`() =
        runTest {
            val backend = Backend()
            val service = WaylandKeyboardPaste(backend, notifications) { true }
            for (keys in listOf(emptyList(), listOf(K.CTRL), listOf(K.A, K.B))) {
                assertFalse(service.paste(keys) { error("Must not change content") })
            }
            assertTrue(backend.events.isEmpty())
        }

    @Test
    fun `paste commits are serialized with focus and injection`() =
        runTest {
            val backend = Backend()
            val focusEntered = CompletableDeferred<Unit>()
            val releaseFocus = CompletableDeferred<Unit>()
            var firstFocus = true
            val service =
                WaylandKeyboardPaste(backend, notifications) {
                    if (firstFocus) {
                        firstFocus = false
                        focusEntered.complete(Unit)
                        releaseFocus.await()
                    }
                    true
                }
            val prepared = mutableListOf<Int>()
            val first =
                async {
                    service.paste(ctrlV) {
                        prepared += 1
                        true
                    }
                }
            focusEntered.await()
            val second =
                async {
                    service.paste(ctrlV) {
                        prepared += 2
                        true
                    }
                }
            runCurrent()
            assertEquals(listOf(1), prepared)
            assertTrue(backend.events.isEmpty())
            releaseFocus.complete(Unit)
            assertTrue(first.await())
            assertTrue(second.await())
            assertEquals(listOf(1, 2), prepared)
            assertEquals(expectedChord + expectedChord, backend.events)
        }

    @Test
    fun `uncertain failed down is released without retrying input`() =
        runTest {
            val events = mutableListOf<Pair<Int, Boolean>>()
            assertFailsWith<IllegalStateException> {
                sendPasteChord(listOf(0xffe3, 0x76)) { key, pressed ->
                    events += key to pressed
                    if (key == 0x76 && pressed) error("Uncertain send")
                }
            }
            assertEquals(expectedChord, events)
        }

    @Test
    fun `cancellation still releases every modifier and preserves the cancellation`() =
        runTest {
            val events = mutableListOf<Pair<Int, Boolean>>()
            val cancelled = CancellationException("Stop")
            val thrown =
                assertFailsWith<CancellationException> {
                    sendPasteChord(listOf(0xffe3, 0x76)) { key, pressed ->
                        events += key to pressed
                        if (key == 0x76 && pressed) throw cancelled
                        if (key == 0x76 && !pressed) error("Release unavailable")
                    }
                }
            assertSame(cancelled, thrown)
            assertEquals(1, thrown.suppressed.size)
            assertEquals(expectedChord, events)
        }

    @Test
    fun `one failed release does not skip remaining modifiers`() =
        runTest {
            val events = mutableListOf<Pair<Int, Boolean>>()
            assertFailsWith<IllegalStateException> {
                sendPasteChord(listOf(0xffe3, 0x76)) { key, pressed ->
                    events += key to pressed
                    if (key == 0x76 && !pressed) error("Release unavailable")
                }
            }
            assertEquals(expectedChord, events)
        }

    @Test
    fun `portal uses keysyms instead of X11 physical keycodes`() {
        assertEquals(listOf(0xffe3, 0x76), pasteKeysyms(listOf(K.V, K.CTRL)))
        assertEquals(listOf(0xffe3, 0xffe1, 0x76), pasteKeysyms(listOf(K.CTRL, K.SHIFT, K.V)))
        assertEquals(listOf(0xffe9, 0xffeb, 0xff0d), pasteKeysyms(listOf(K.ALT, K.COMMAND, K.ENTER)))
        assertEquals(listOf(0xffbe), pasteKeysyms(listOf(K.F1)))
        assertEquals(listOf(0xffd1), pasteKeysyms(listOf(K.F20)))
        assertEquals(listOf(0x2c), pasteKeysyms(listOf(K.COMMA)))
        assertEquals(listOf(0xff08), pasteKeysyms(listOf(K.BACKSPACE)))
        assertEquals(listOf(0xff53), pasteKeysyms(listOf(K.RIGHT)))
    }
}
