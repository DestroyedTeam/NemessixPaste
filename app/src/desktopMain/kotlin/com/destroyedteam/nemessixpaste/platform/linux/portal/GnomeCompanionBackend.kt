package com.destroyedteam.nemessixpaste.platform.linux.portal

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.future.await
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path

internal const val GNOME_COMPANION = "com.destroyedteam.NemessixPaste.GnomeCompanion1"
private const val COMPANION_PATH = "/com/destroyedteam/NemessixPaste/GnomeCompanion1"

/** Local trial opt-in only. Never detect GNOME and silently replace a consented backend. */
internal fun gnomeCompanionOptedIn(environment: Map<String, String> = System.getenv()): Boolean {
    if (environment["XDG_SESSION_TYPE"] != "wayland" ||
        environment["XDG_CURRENT_DESKTOP"].orEmpty().split(':').none { it.equals("GNOME", true) }
    ) {
        return false
    }
    val home = environment["HOME"]?.takeIf { it.startsWith('/') } ?: return false
    val config = environment["XDG_CONFIG_HOME"]?.takeIf { it.startsWith('/') } ?: "$home/.config"
    return runCatching {
        val marker = Path.of(config, "nemessixpaste", "gnome-paste-v1.enabled")
        Files.isRegularFile(marker, LinkOption.NOFOLLOW_LINKS) &&
            Files.size(marker) <= 16 &&
            Files.readString(marker).trim() == "1"
    }.getOrDefault(false)
}

/** The companion never accepts arbitrary keysyms: only the two conventional paste chords. */
internal fun gnomePasteMode(symbols: List<Int>): Int =
    when (symbols.toSet()) {
        setOf(0xffe3, 0x76) -> 0
        setOf(0xffe3, 0xffe1, 0x76) -> 1
        else -> error("GNOME companion supports only Ctrl+V or Ctrl+Shift+V")
    }

internal class GnomeCompanionBackend : WaylandKeyboardBackend {
    override val name = "gnome-companion"
    override val authorizationChangesFocus = false
    override val status = MutableStateFlow("stopped")

    @Volatile private var connection: GioSessionBus? = null

    @Volatile private var owner: String? = null

    override suspend fun authorize() {
        if (status.value == "ready") return
        close()
        status.value = "pending"
        try {
            val bus = GioSessionBus(GNOME_COMPANION)
            connection = bus
            bus.disconnected.whenComplete { _, _ ->
                if (connection === bus) status.value = "unavailable"
            }

            suspend fun nameOwner(name: String): String =
                bus
                    .call(
                        "org.freedesktop.DBus",
                        "GetNameOwner",
                        "(${variantString(name)},)",
                        "/org/freedesktop/DBus",
                        "org.freedesktop.DBus",
                    ).await()
                    .single() as String

            val shellOwner = nameOwner("org.gnome.Shell")
            check(shellOwner.startsWith(':') && nameOwner(GNOME_COMPANION) == shellOwner) {
                "Companion is not exported by GNOME Shell"
            }
            owner = shellOwner // Pin the unique owner; never call an opportunistic replacement.
            check((call("Connect", "()").single() as Number).toInt() == 1) {
                "Unsupported GNOME companion protocol"
            }
            check(connection === bus && !bus.disconnected.isDone)
            status.value = "ready"
        } catch (e: Exception) {
            close()
            status.value = "unavailable"
            throw e
        }
    }

    private suspend fun call(
        method: String,
        parameters: String,
    ): List<Any?> {
        val bus = connection ?: error("GNOME companion disconnected")
        val peer = owner ?: error("GNOME companion identity unavailable")
        return bus.call(GNOME_COMPANION, method, parameters, COMPANION_PATH, peer).await()
    }

    override suspend fun beginPaste(symbols: List<Int>): String {
        val mode = gnomePasteMode(symbols)
        return (call("BeginPaste", "(uint32 $mode,)").single() as String).also {
            require(it.matches(Regex("[0-9a-f-]{36}"))) { "Invalid paste ticket" }
        }
    }

    override suspend fun pasteChord(
        symbols: List<Int>,
        ticket: String?,
    ) {
        gnomePasteMode(symbols)
        requireNotNull(ticket)
        check(call("Paste", "(${variantString(ticket)},)").single() == true) {
            "GNOME companion did not deliver paste"
        }
    }

    override suspend fun cancelPaste(ticket: String) {
        call("Cancel", "(${variantString(ticket)},)")
    }

    override suspend fun key(
        symbol: Int,
        pressed: Boolean,
    ): Unit = error("Individual key injection is not exposed by GNOME companion")

    override fun close() {
        val old = connection
        connection = null
        owner = null
        old?.close()
        status.value = "stopped"
    }
}
