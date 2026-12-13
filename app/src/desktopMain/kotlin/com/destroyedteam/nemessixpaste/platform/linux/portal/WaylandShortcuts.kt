package com.destroyedteam.nemessixpaste.platform.linux.portal

import com.destroyedteam.nemessixpaste.i18n.GlobalCopywriter
import com.destroyedteam.nemessixpaste.listener.DesktopShortcutKeys
import com.destroyedteam.nemessixpaste.listener.GlobalListener
import com.destroyedteam.nemessixpaste.listener.KeyboardKey
import com.destroyedteam.nemessixpaste.listener.LinuxKeyboardKeys
import com.destroyedteam.nemessixpaste.listener.ShortcutKeys
import com.destroyedteam.nemessixpaste.listener.ShortcutKeysAction
import com.destroyedteam.nemessixpaste.listener.sameShortcutAs
import com.destroyedteam.nemessixpaste.notification.MessageType
import com.destroyedteam.nemessixpaste.notification.NotificationManager
import com.destroyedteam.nemessixpaste.path.AppPathProvider
import com.destroyedteam.nemessixpaste.utils.getSystemProperty
import com.github.kwhat.jnativehook.keyboard.NativeKeyEvent
import com.sun.jna.Native
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.future.await
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import java.awt.Frame
import java.awt.Window
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

object WaylandSession {
    val enabled: Boolean =
        System.getProperty("os.name").startsWith("Linux") &&
            (
                System.getenv("XDG_SESSION_TYPE")?.equals("wayland", true) == true ||
                    (
                        System.getenv("XDG_SESSION_TYPE").isNullOrBlank() &&
                            !System.getenv("WAYLAND_DISPLAY").isNullOrBlank()
                    )
            )

    @Volatile var globalShortcutActive: Boolean = false
}

data class WaylandShortcutStatus(
    val phase: String = "stopped",
    val bindings: Map<String, String> = emptyMap(),
    val conflicts: Set<String> = emptySet(),
)

internal fun grantedShortcutStatus(bindings: Map<String, String>): WaylandShortcutStatus {
    val conflicts =
        bindings.entries
            .filter { it.value.isNotBlank() }
            .groupBy { it.value }
            .values
            .filter { it.size > 1 }
            .flatten()
            .map { it.key }
            .toSet()
    val phase =
        when {
            DesktopShortcutKeys.SHOW_SEARCH in conflicts -> "conflict"
            bindings[DesktopShortcutKeys.SHOW_SEARCH].isNullOrBlank() -> "unavailable"
            else -> "ready"
        }
    return WaylandShortcutStatus(phase, bindings, conflicts)
}

object WaylandShortcutState {
    val status = MutableStateFlow(WaylandShortcutStatus())
}

internal fun portalTrigger(keys: List<KeyboardKey>): String? {
    val modifiers =
        mapOf(
            LinuxKeyboardKeys.CTRL.code to "CTRL",
            LinuxKeyboardKeys.ALT.code to "ALT",
            LinuxKeyboardKeys.SHIFT.code to "SHIFT",
            LinuxKeyboardKeys.COMMAND.code to "LOGO",
        )
    val primary = keys.filter { it.code !in modifiers }
    if (primary.size != 1) return null
    val name = primary.single().name
    val symbol =
        when (name) {
            "Space" -> "space"
            "Enter" -> "Return"
            "Esc" -> "Escape"
            "⌫" -> "BackSpace"
            "↑" -> "Up"
            "↓" -> "Down"
            "←" -> "Left"
            "→" -> "Right"
            "," -> "comma"
            "." -> "period"
            "/" -> "slash"
            ";" -> "semicolon"
            "'" -> "apostrophe"
            "[" -> "bracketleft"
            "]" -> "bracketright"
            "\\" -> "backslash"
            "=" -> "equal"
            "-" -> "minus"
            "`" -> "grave"
            else -> if (name.length == 1) name.lowercase() else name
        }
    if (!symbol.matches(Regex("[A-Za-z0-9_]+"))) return null
    return (keys.mapNotNull { modifiers[it.code] }.distinct() + symbol).joinToString("+")
}

/** Portal receives exclusive global chords; the AWT listener only sees our own windows. */
class WaylandGlobalListener(
    private val native: GlobalListener,
    private val keys: ShortcutKeys,
    private val actions: ShortcutKeysAction,
    private val notifications: NotificationManager,
    private val copywriter: GlobalCopywriter,
    private val appPaths: AppPathProvider,
) : GlobalListener {
    private val logger = KotlinLogging.logger {}
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val revision = MutableStateFlow(0)
    private var job: Job? = null

    @Volatile private var configureAction: (() -> Unit)? = null

    override fun isRegistered(): Boolean = WaylandShortcutState.status.value.phase == "ready"

    fun retry() {
        if (WaylandShortcutState.status.value.phase == "pending") return
        revision.value += 1
    }

    fun configure() {
        if (WaylandShortcutState.status.value.phase == "pending") return
        configureAction?.invoke() ?: retry()
    }

    @Synchronized
    override fun start() {
        if (!getSystemProperty().get("globalListener", "false").toBoolean() || job?.isActive == true) return
        native.start()
        job =
            scope.launch {
                combine(keys.shortcutKeysCore, revision) { core, _ -> core }.collectLatest { core ->
                    WaylandShortcutState.status.value = WaylandShortcutStatus("pending")
                    try {
                        ensurePortalDesktopEntry(appPaths)
                        GioSessionBus().use { bus ->
                            bus.registerHostApp(PORTAL_APP_ID).await()
                            val portalVersion =
                                (
                                    bus
                                        .call(
                                            "org.freedesktop.DBus.Properties",
                                            "Get",
                                            "('org.freedesktop.portal.GlobalShortcuts', 'version')",
                                        ).await()
                                        .firstOrNull() as? Number
                                )?.toInt()
                                    ?: 1
                            val paste = core.keys[DesktopShortcutKeys.PASTE].orEmpty()
                            val bindings =
                                core.keys
                                    .filter { (name, chord) ->
                                        name != DesktopShortcutKeys.PASTE &&
                                            name != DesktopShortcutKeys.HIDE_WINDOW &&
                                            chord.isNotEmpty() &&
                                            !chord.sameShortcutAs(paste)
                                    }.mapValues { (_, chord) ->
                                        requireNotNull(portalTrigger(chord)) { "Unsupported shortcut" }
                                    }
                            require(DesktopShortcutKeys.SHOW_SEARCH in bindings) { "Recall shortcut is not configured" }
                            val sessionToken = "np_" + UUID.randomUUID().toString().replace("-", "")
                            val created =
                                withTimeout(15_000) {
                                    bus
                                        .request(GioSessionBus.SHORTCUTS, "CreateSession") { token ->
                                            "({'handle_token': <${variantString(
                                                token,
                                            )}>, 'session_handle_token': <${variantString(sessionToken)}>},)"
                                        }.await()
                                }
                            val session = created["session_handle"] as? String ?: error("Missing portal session")
                            require(session.startsWith(GioSessionBus.ROOT + "/session/"))
                            val pressed = mutableSetOf<String>()
                            val changedBindings = AtomicReference<Any?>(null)
                            val bindingConfirmed = AtomicBoolean(false)
                            val closed = CompletableDeferred<Unit>()
                            bus.disconnected.whenComplete { _, _ ->
                                if (job?.isActive ==
                                    true
                                ) {
                                    WaylandShortcutState.status.value = WaylandShortcutStatus("unavailable")
                                }
                                closed.complete(Unit)
                            }
                            configureAction = {
                                scope.launch {
                                    runCatching {
                                        if (portalVersion >= 2) {
                                            val parentWindow = resolvePortalParentWindow()
                                            bus
                                                .call(
                                                    GioSessionBus.SHORTCUTS,
                                                    "ConfigureShortcuts",
                                                    "(objectpath ${variantString(
                                                        session,
                                                    )}, ${variantString(parentWindow)}, @a{sv} {})",
                                                ).await()
                                        } else if (System
                                                .getenv(
                                                    "XDG_CURRENT_DESKTOP",
                                                ).orEmpty()
                                                .contains("GNOME", true)
                                        ) {
                                            ProcessBuilder(
                                                "gnome-control-center",
                                                "applications",
                                                PORTAL_APP_ID,
                                            ).start()
                                        } else {
                                            revision.value += 1
                                        }
                                    }.onFailure { logger.warn(it) { "Could not open compositor shortcut settings" } }
                                }
                            }

                            fun updateBindings(value: Any?) {
                                val effective = parsePortalGrantedBindings(value, bindings.keys)
                                WaylandShortcutState.status.value = grantedShortcutStatus(effective)
                            }
                            bus
                                .subscribe(GioSessionBus.SHORTCUTS, "Activated") { _, values ->
                                    if (values.firstOrNull() == session &&
                                        WaylandShortcutState.status.value.phase in setOf("ready", "conflict")
                                    ) {
                                        val id = values.getOrNull(1) as? String
                                        if (id in WaylandShortcutState.status.value.bindings &&
                                            id !in WaylandShortcutState.status.value.conflicts &&
                                            id != null &&
                                            pressed.add(id)
                                        ) {
                                            WaylandSession.globalShortcutActive = true
                                            logger.info { "Wayland portal activated $id" }
                                            actions.action(
                                                id,
                                                NativeKeyEvent(
                                                    NativeKeyEvent.NATIVE_KEY_PRESSED,
                                                    0,
                                                    0,
                                                    NativeKeyEvent.VC_UNDEFINED,
                                                    NativeKeyEvent.CHAR_UNDEFINED,
                                                ),
                                            )
                                        }
                                    }
                                }.await()
                            bus
                                .subscribe(GioSessionBus.SHORTCUTS, "Deactivated") { _, values ->
                                    if (values.firstOrNull() == session) {
                                        pressed.remove(values.getOrNull(1))
                                        WaylandSession.globalShortcutActive = pressed.isNotEmpty()
                                    }
                                }.await()
                            bus
                                .subscribe(GioSessionBus.SHORTCUTS, "ShortcutsChanged") { _, values ->
                                    if (values.firstOrNull() ==
                                        session
                                    ) {
                                        pressed.clear()
                                        WaylandSession.globalShortcutActive = false
                                        changedBindings.set(values.getOrNull(1))
                                        if (bindingConfirmed.get()) updateBindings(changedBindings.get())
                                    }
                                }.await()
                            bus
                                .subscribe("org.freedesktop.portal.Session", "Closed") { path, _ ->
                                    if (path ==
                                        session
                                    ) {
                                        WaylandShortcutState.status.value = WaylandShortcutStatus("unavailable")
                                        closed.complete(Unit)
                                    }
                                }.await()
                            val definitions =
                                bindings.entries.joinToString(",") { (id, trigger) ->
                                    "(${variantString(
                                        id,
                                    )}, {'description': <${variantString(
                                        copywriter.getText(id),
                                    )}>, 'preferred_trigger': <${variantString(trigger)}>})"
                                }
                            val parentWindow = resolvePortalParentWindow()
                            val bound =
                                try {
                                    withTimeout(120_000) {
                                        bus
                                            .request(GioSessionBus.SHORTCUTS, "BindShortcuts") { token ->
                                                "(objectpath ${variantString(
                                                    session,
                                                )}, @a(sa{sv}) [$definitions], ${variantString(
                                                    parentWindow,
                                                )}, {'handle_token': <${variantString(
                                                    token,
                                                )}>})"
                                            }.await()
                                    }
                                } catch (error: PortalDeniedException) {
                                    // GNOME 48.0 can return response=2 AFTER binding shortcuts
                                    // (upstream fix 54087ebf0b46), sometimes with an empty results
                                    // dict or before ShortcutsChanged arrives. Always verify via
                                    // ListShortcuts on GNOME response=2, and still fail closed if
                                    // ListShortcuts reports no granted bindings (genuine denial).
                                    if (!canReadBackGnomeBinding(error, changedBindings.get())) throw error
                                    val confirmed =
                                        withTimeout(5_000) {
                                            bus
                                                .request(GioSessionBus.SHORTCUTS, "ListShortcuts") { token ->
                                                    "(objectpath ${variantString(
                                                        session,
                                                    )}, {'handle_token': <${variantString(token)}>})"
                                                }.await()
                                        }
                                    val validated =
                                        validateGnomeReadbackShortcuts(
                                            listedShortcuts = confirmed["shortcuts"],
                                            requestedIds = bindings.keys,
                                            changedBindings = changedBindings.get(),
                                        )
                                            ?: run {
                                                logger.warn {
                                                    "GNOME ListShortcuts readback after BindShortcuts response=2 " +
                                                        "reported no active recall shortcut; keeping denied state " +
                                                        "(parentWindow='${parentWindow.ifEmpty { "<none>" }}')"
                                                }
                                                throw error
                                            }
                                    logger.info {
                                        "GNOME binding confirmed by ListShortcuts after BindShortcuts response=2 " +
                                            "(parentWindow='${parentWindow.ifEmpty { "<none>" }}', granted=$validated)"
                                    }
                                    confirmed
                                }
                            bindingConfirmed.set(true)
                            updateBindings(bound["shortcuts"])
                            val finalStatus = WaylandShortcutState.status.value
                            val parentLabel = parentWindow.ifEmpty { "<none>" }
                            logger.info {
                                "Wayland portal binding result: phase=${finalStatus.phase} " +
                                    "portalVersion=$portalVersion parentWindow='$parentLabel' " +
                                    "bindings=${finalStatus.bindings} conflicts=${finalStatus.conflicts}"
                            }
                            closed.await()
                        }
                    } catch (e: TimeoutCancellationException) {
                        logger.warn { "Wayland global shortcut registration timed out" }
                        WaylandShortcutState.status.value = WaylandShortcutStatus("unavailable")
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        val phase = if (e is PortalDeniedException) "denied" else "unavailable"
                        logger.warn(e) {
                            "Wayland global shortcut registration failed (phase=$phase, " +
                                "desktop='${System.getenv("XDG_CURRENT_DESKTOP").orEmpty()}'); " +
                                "open Keyboard & Accessibility settings to retry or authorize global shortcuts"
                        }
                        WaylandShortcutState.status.value = WaylandShortcutStatus(phase)
                        notifications.sendNotification(
                            title = { it.getText("failed_to_register_keyboard_listener") },
                            messageType = MessageType.Error,
                        )
                    } finally {
                        WaylandSession.globalShortcutActive = false
                        configureAction = null
                    }
                }
            }
    }

    @Synchronized
    override fun stop() {
        job?.cancel()
        job = null
        WaylandShortcutState.status.value = WaylandShortcutStatus()
        native.stop()
    }
}

internal fun formatX11PortalParentWindow(windowId: Long): String =
    if (windowId > 0L) "x11:${windowId.toString(16)}" else ""

internal fun resolvePortalParentWindow(
    windowsProvider: () -> Array<Window> = { Window.getWindows() },
    windowIdLookup: (Window) -> Long = { window -> Native.getWindowID(window) },
): String =
    runCatching {
        val candidates =
            windowsProvider()
                .filter { window ->
                    window.isShowing &&
                        window.isDisplayable &&
                        window.width > 1 &&
                        window.height > 1
                }.sortedByDescending { window ->
                    when {
                        window.isFocused -> 3
                        window.isActive -> 2
                        window is Frame -> 1
                        else -> 0
                    }
                }
        candidates
            .firstNotNullOfOrNull { window ->
                runCatching { windowIdLookup(window) }
                    .getOrNull()
                    ?.takeIf { it > 0L }
                    ?.let(::formatX11PortalParentWindow)
            }.orEmpty()
    }.getOrDefault("")

internal fun parsePortalGrantedBindings(
    value: Any?,
    requestedIds: Set<String>,
): Map<String, String> =
    (value as? List<*>)
        .orEmpty()
        .mapNotNull { entry ->
            val pair = entry as? List<*> ?: return@mapNotNull null
            val id = pair.getOrNull(0) as? String ?: return@mapNotNull null
            val properties = pair.getOrNull(1) as? Map<*, *> ?: return@mapNotNull null
            if (id !in requestedIds) return@mapNotNull null
            id to (properties["trigger_description"] as? String ?: "")
        }.toMap()

internal fun canReadBackGnomeBinding(
    error: PortalDeniedException,
    changedBindings: Any? = null,
    desktop: String = System.getenv("XDG_CURRENT_DESKTOP").orEmpty(),
): Boolean {
    // Allow unconditional ListShortcuts readback verification on GNOME when BindShortcuts
    // returns response=2 (GNOME 48 bug). Response=1 (explicit user cancel) and non-GNOME
    // compositors stay strictly fail-closed; changedBindings is accepted for compatibility.
    val ignoredChanged = changedBindings
    return desktop.contains("GNOME", true) && error.response == 2 && (ignoredChanged == null || ignoredChanged != Unit)
}

internal fun validateGnomeReadbackShortcuts(
    listedShortcuts: Any?,
    requestedIds: Set<String>,
    changedBindings: Any? = null,
): Map<String, String>? {
    val listed = parsePortalGrantedBindings(listedShortcuts, requestedIds)
    val hasRequiredGrant =
        if (DesktopShortcutKeys.SHOW_SEARCH in requestedIds) {
            !listed[DesktopShortcutKeys.SHOW_SEARCH].isNullOrBlank()
        } else {
            listed.values.any { it.isNotBlank() }
        }
    if (!hasRequiredGrant) return null
    val changed = parsePortalGrantedBindings(changedBindings, requestedIds)
    if (changed.isNotEmpty() && changed != listed) {
        // Prefer authoritative ListShortcuts state when ShortcutsChanged lagged behind.
        return listed
    }
    return listed
}
