package com.destroyedteam.nemessixpaste.platform.linux.portal

import com.destroyedteam.nemessixpaste.app.AppFileType
import com.destroyedteam.nemessixpaste.listener.KeyboardKey
import com.destroyedteam.nemessixpaste.notification.MessageType
import com.destroyedteam.nemessixpaste.notification.NotificationManager
import com.destroyedteam.nemessixpaste.path.AppPathProvider
import com.destroyedteam.nemessixpaste.utils.mainDispatcher
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.future.await
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.awt.Window
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermissions
import java.util.UUID
import kotlin.time.Duration.Companion.milliseconds

internal interface WaylandKeyboardBackend : AutoCloseable {
    val status: StateFlow<String>
    val name: String get() = "portal"
    val authorizationChangesFocus: Boolean get() = true

    suspend fun authorize()

    suspend fun beginPaste(symbols: List<Int>): String? = null

    suspend fun pasteChord(
        symbols: List<Int>,
        ticket: String?,
    ) = sendPasteChord(symbols, ::key)

    suspend fun cancelPaste(ticket: String) {}

    suspend fun key(
        symbol: Int,
        pressed: Boolean,
    )
}

/** Only the user-requested paste chord is sent; no screen/pointer access or network connection. */
class WaylandKeyboardPaste internal constructor(
    private val backend: WaylandKeyboardBackend,
    private val notifications: NotificationManager,
    private val waitForFocus: suspend () -> Boolean = ::awaitWaylandPasteFocus,
) : AutoCloseable {
    constructor(paths: AppPathProvider, notifications: NotificationManager) :
        this(if (gnomeCompanionOptedIn()) GnomeCompanionBackend() else PortalKeyboardBackend(paths), notifications)

    private val logger = KotlinLogging.logger {}
    private val mutex = Mutex()
    val status: StateFlow<String> get() = backend.status

    suspend fun authorize() = mutex.withLock { authorizeLocked() }

    private suspend fun authorizeLocked() {
        try {
            withContext(Dispatchers.IO) { backend.authorize() }
            if (backend.authorizationChangesFocus) {
                notifications.sendNotification(
                    title = { it.getText("wayland_paste_ready") },
                    messageType = MessageType.Info,
                    duration = 8000,
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.warn(e) { "Wayland keyboard authorization failed" }
            failed()
        }
    }

    /** Serialize content commit, focus yield and key injection as one paste transaction. */
    suspend fun paste(
        keys: List<KeyboardKey>,
        prepareAndHide: suspend () -> Boolean = { true },
    ): Boolean =
        mutex.withLock {
            if (status.value != "ready") {
                authorizeLocked()
                // Consent can move focus and take arbitrarily long. Never replay a stale
                // paste gesture after it; the next explicit selection uses the ready session.
                if (backend.authorizationChangesFocus || status.value != "ready") return@withLock false
            }
            var ticket: String? = null
            try {
                val symbols = pasteKeysyms(keys)
                // Pin the compositor target before committing content or hiding the shelf.
                ticket = withContext(Dispatchers.IO) { backend.beginPaste(symbols) }
                if (!prepareAndHide()) return@withLock false
                check(waitForFocus()) { "NemessixPaste has not yielded keyboard focus" }
                withContext(Dispatchers.IO) {
                    backend.pasteChord(symbols, ticket)
                }
                logger.info { "Wayland keyboard ${backend.name} delivered paste chord" }
                true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.warn(e) { "Wayland automatic paste failed; no keystroke retry" }
                failed()
                false
            } finally {
                ticket?.let { pending ->
                    withContext(NonCancellable + Dispatchers.IO) {
                        runCatching { backend.cancelPaste(pending) }
                            .onFailure { logger.debug { "Paste ticket cleanup unavailable; server expiry applies" } }
                    }
                }
            }
        }

    private fun failed() {
        notifications.sendNotification(
            title = { it.getText("wayland_paste_failed") },
            messageType = MessageType.Error,
            duration = 8000,
        )
    }

    override fun close() = backend.close()
}

/** No blind delay-only injection: wait until our AWT windows and recall chord release focus. */
private suspend fun awaitWaylandPasteFocus(): Boolean =
    withTimeoutOrNull(1500) {
        var clearSamples = 0
        while (clearSamples < 3) {
            val ownFocus = withContext(mainDispatcher) { Window.getWindows().any { it.isActive || it.isFocused } }
            clearSamples = if (ownFocus || WaylandSession.globalShortcutActive) 0 else clearSamples + 1
            delay(30.milliseconds)
        }
        true
    } ?: false

internal fun pasteKeysyms(keys: List<KeyboardKey>): List<Int> {
    val modifierNames = setOf("Ctrl", "Alt", "Shift", "Super")
    require(keys.count { it.name !in modifierNames } == 1) { "Paste needs one primary key" }
    return keys
        .sortedBy { if (it.name in modifierNames) 0 else 1 }
        .map { key ->
            when (key.name) {
                "Ctrl" -> 0xffe3
                "Alt" -> 0xffe9
                "Shift" -> 0xffe1
                "Super" -> 0xffeb
                "Enter" -> 0xff0d
                "Esc" -> 0xff1b
                "Tab" -> 0xff09
                "⌫" -> 0xff08
                "Delete" -> 0xffff
                "Space" -> 0x20
                "←" -> 0xff51
                "↑" -> 0xff52
                "→" -> 0xff53
                "↓" -> 0xff54
                else ->
                    when {
                        key.name.matches(Regex("F([1-9]|1[0-9]|20)")) -> 0xffbd + key.name.drop(1).toInt()
                        key.name.length == 1 && key.name.single().code in 0x21..0x7e ->
                            key.name
                                .lowercase()
                                .single()
                                .code
                        else -> error("Unsupported paste key")
                    }
            }
        }.distinct()
}

internal suspend fun sendPasteChord(
    symbols: List<Int>,
    send: suspend (Int, Boolean) -> Unit,
) {
    val pressed = mutableListOf<Int>()
    var primaryFailure: Throwable? = null
    try {
        for (symbol in symbols) {
            pressed.add(symbol) // An uncertain failed send may already have reached the compositor.
            send(symbol, true)
        }
    } catch (e: Throwable) {
        primaryFailure = e
        throw e
    } finally {
        withContext(NonCancellable) {
            var failure: Exception? = null
            for (symbol in pressed.asReversed()) {
                try {
                    send(symbol, false)
                } catch (e: Exception) {
                    failure = e
                }
            }
            failure?.let { releaseFailure ->
                // A release error must not hide cancellation or the original failed send.
                primaryFailure?.addSuppressed(releaseFailure) ?: throw releaseFailure
            }
        }
    }
}

private class PortalKeyboardBackend(
    private val paths: AppPathProvider,
) : WaylandKeyboardBackend {
    private val logger = KotlinLogging.logger {}
    override val status = MutableStateFlow("stopped")

    @Volatile private var connection: GioSessionBus? = null

    @Volatile private var session: String? = null

    override suspend fun authorize() {
        if (status.value == "ready") return
        close()
        status.value = "pending"
        try {
            ensurePortalDesktopEntry(paths)
            val bus = GioSessionBus()
            connection = bus
            bus.disconnected.whenComplete { _, _ ->
                if (connection === bus) {
                    session = null
                    status.value = "unavailable"
                }
            }
            bus.registerHostApp(PORTAL_APP_ID).await()
            val version =
                (
                    bus
                        .call("org.freedesktop.DBus.Properties", "Get", "('$REMOTE', 'version')")
                        .await()
                        .single() as Number
                ).toInt()
            val token = "np_keyboard_" + UUID.randomUUID().toString().replace("-", "")
            val created =
                withTimeout(15_000) {
                    bus
                        .request(REMOTE, "CreateSession") { handle ->
                            "({'handle_token': <${variantString(
                                handle,
                            )}>, 'session_handle_token': <${variantString(token)}>},)"
                        }.await()
                }
            val handle = created["session_handle"] as? String ?: error("Missing keyboard session")
            require(handle.startsWith(GioSessionBus.ROOT + "/session/"))
            session = handle
            bus
                .subscribe("org.freedesktop.portal.Session", "Closed") { path, _ ->
                    if (path == handle && connection === bus) {
                        session = null
                        status.value = "unavailable"
                        bus.close()
                    }
                }.await()
            val restore = if (version >= 2) takeRestoreToken() else null
            val persistence = if (version >= 2) ", 'persist_mode': <uint32 2>" else ""
            val restoreOption = restore?.let { ", 'restore_token': <${variantString(it)}>" }.orEmpty()
            withTimeout(15_000) {
                bus
                    .request(REMOTE, "SelectDevices") { request ->
                        "(objectpath ${variantString(handle)}, {'handle_token': <${variantString(request)}>, " +
                            "'types': <uint32 1>$persistence$restoreOption})"
                    }.await()
            }
            val granted =
                withTimeout(120_000) {
                    bus
                        .request(REMOTE, "Start") { request ->
                            "(objectpath ${variantString(handle)}, '', {'handle_token': <${variantString(request)}>})"
                        }.await()
                }
            check((granted["devices"] as? Number)?.toInt()?.and(1) == 1) { "Keyboard control was not granted" }
            check(connection === bus && session == handle) { "Keyboard session closed during authorization" }
            (granted["restore_token"] as? String)?.let { tokenValue ->
                runCatching { saveRestoreToken(tokenValue) }.onFailure {
                    // Persistence is optional; the granted live session remains usable.
                    logger.warn { "Keyboard permission could not be saved for the next launch" }
                }
            }
            status.value = "ready"
            logger.info { "Wayland keyboard-only portal authorization ready" }
        } catch (e: Exception) {
            close()
            status.value = if (e is PortalDeniedException) "denied" else "unavailable"
            throw e
        }
    }

    override suspend fun key(
        symbol: Int,
        pressed: Boolean,
    ) {
        val bus = connection ?: error("Keyboard session unavailable")
        val handle = session ?: error("Keyboard session unavailable")
        check(status.value == "ready")
        bus
            .call(
                REMOTE,
                "NotifyKeyboardKeysym",
                "(objectpath ${variantString(handle)}, @a{sv} {}, int32 $symbol, uint32 ${if (pressed) 1 else 0})",
            ).await()
    }

    private val tokenFile get() = paths.resolve("wayland-keyboard-restore-token", AppFileType.USER).toNioPath()

    private fun takeRestoreToken(): String? {
        val file = tokenFile
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) return null
        if (Files.size(file) > 4096) return null
        val value = Files.readString(file)
        Files.delete(file) // Portal restore tokens are single use.
        return value.takeIf { it.isNotBlank() && '\u0000' !in it }
    }

    private fun saveRestoreToken(value: String) {
        require(value.length <= 4096 && '\u0000' !in value)
        val file = tokenFile
        Files.createDirectories(file.parent)
        val tmp =
            Files.createTempFile(
                file.parent,
                ".keyboard-token-",
                ".tmp",
                PosixFilePermissions.asFileAttribute(
                    PosixFilePermissions.fromString("rw-------"),
                ),
            )
        try {
            Files.writeString(tmp, value)
            Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(tmp)
        }
    }

    override fun close() {
        val bus = connection
        connection = null
        session = null
        status.value = "stopped"
        bus?.close()
    }

    companion object {
        private const val REMOTE = "org.freedesktop.portal.RemoteDesktop"
    }
}
