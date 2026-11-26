package com.destroyedteam.nemessixpaste.platform.linux.portal

import com.destroyedteam.nemessixpaste.notification.NotificationManager
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import com.destroyedteam.nemessixpaste.listener.LinuxKeyboardKeys as K

class GnomeCompanionBackendTest {
    private class Companion : WaylandKeyboardBackend {
        override val status = MutableStateFlow("stopped")
        override val authorizationChangesFocus = false
        val calls = mutableListOf<String>()
        var fail = false

        override suspend fun authorize() {
            calls += "connect"
            status.value = "ready"
        }

        override suspend fun beginPaste(symbols: List<Int>): String {
            gnomePasteMode(symbols)
            calls += "begin"
            return "ticket"
        }

        override suspend fun pasteChord(
            symbols: List<Int>,
            ticket: String?,
        ) {
            calls += "paste"
            check(!fail) { "Uncertain delivery" }
        }

        override suspend fun cancelPaste(ticket: String) {
            calls += "cancel"
        }

        override suspend fun key(
            symbol: Int,
            pressed: Boolean,
        ): Unit = error("No individual keys")

        override fun close() {
            status.value = "stopped"
        }
    }

    @Test
    fun `first companion connection neither steals focus nor discards the explicit gesture`() =
        runTest {
            val backend = Companion()
            val service = WaylandKeyboardPaste(backend, mockk<NotificationManager>(relaxed = true)) { true }
            assertTrue(
                service.paste(listOf(K.CTRL, K.V)) {
                    backend.calls += "prepare"
                    true
                },
            )
            assertEquals(listOf("connect", "begin", "prepare", "paste", "cancel"), backend.calls)
        }

    @Test
    fun `uncertain companion delivery never falls back to portal or retries`() =
        runTest {
            val backend = Companion().apply { fail = true }
            val service = WaylandKeyboardPaste(backend, mockk<NotificationManager>(relaxed = true)) { true }
            assertFalse(service.paste(listOf(K.CTRL, K.V)))
            assertEquals(listOf("connect", "begin", "paste", "cancel"), backend.calls)
        }

    @Test
    fun `failed preparation and cancellation invalidate the armed ticket`() =
        runTest {
            val backend = Companion()
            val service = WaylandKeyboardPaste(backend, mockk<NotificationManager>(relaxed = true)) { true }
            assertFalse(service.paste(listOf(K.CTRL, K.V)) { false })
            assertEquals(listOf("connect", "begin", "cancel"), backend.calls)
            backend.calls.clear()
            assertFailsWith<CancellationException> {
                service.paste(listOf(K.CTRL, K.V)) { throw CancellationException("closed") }
            }
            assertEquals(listOf("begin", "cancel"), backend.calls)
        }

    @Test
    fun `unsupported GNOME chord is rejected before content commit`() =
        runTest {
            val backend = Companion()
            val service = WaylandKeyboardPaste(backend, mockk<NotificationManager>(relaxed = true)) { true }
            assertFalse(service.paste(listOf(K.ALT, K.ENTER)) { error("Must not prepare") })
            assertEquals(listOf("connect"), backend.calls)
            assertEquals(0, gnomePasteMode(listOf(0xffe3, 0x76)))
            assertEquals(1, gnomePasteMode(listOf(0xffe1, 0xffe3, 0x76)))
        }

    @Test
    fun `backend is opt in and restricted to GNOME Wayland`() {
        val directory = Files.createTempDirectory("gnome-opt-in")
        try {
            val env =
                mapOf(
                    "HOME" to directory.toString(),
                    "XDG_SESSION_TYPE" to "wayland",
                    "XDG_CURRENT_DESKTOP" to "GNOME",
                    "XDG_CONFIG_HOME" to directory.toString(),
                )
            assertFalse(gnomeCompanionOptedIn(env))
            val marker = directory.resolve("nemessixpaste/gnome-paste-v1.enabled")
            Files.createDirectories(marker.parent)
            Files.writeString(marker, "1\n")
            // A native Windows temp path is not a valid GNOME/Unix HOME. The
            // platform guard must stay closed there, even with a marker present.
            val unixHome = directory.toString().startsWith('/')
            assertEquals(unixHome, gnomeCompanionOptedIn(env))
            assertEquals(unixHome, gnomeCompanionOptedIn(env + ("XDG_CURRENT_DESKTOP" to "ubuntu:GNOME")))
            assertFalse(gnomeCompanionOptedIn(env + ("HOME" to "relative/home")))
            assertFalse(gnomeCompanionOptedIn(env + ("XDG_SESSION_TYPE" to "x11")))
            assertFalse(gnomeCompanionOptedIn(env + ("XDG_CURRENT_DESKTOP" to "KDE")))
            Files.writeString(marker, "0\n")
            assertFalse(gnomeCompanionOptedIn(env))
        } finally {
            directory.toFile().deleteRecursively()
        }
    }
}
