package com.destroyedteam.nemessixpaste.ui.theme

import com.destroyedteam.nemessixpaste.platform.Platform
import com.destroyedteam.nemessixpaste.platform.linux.portal.GioSessionBus
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

internal const val PORTAL_SETTINGS_INTERFACE = "org.freedesktop.portal.Settings"
internal const val PORTAL_APPEARANCE_NAMESPACE = "org.freedesktop.appearance"
internal const val PORTAL_COLOR_SCHEME_KEY = "color-scheme"
internal const val GNOME_INTERFACE_NAMESPACE = "org.gnome.desktop.interface"
internal const val GNOME_GTK_THEME_KEY = "gtk-theme"

/**
 * Interprets the XDG Desktop Portal `org.freedesktop.appearance` `color-scheme` value:
 * - `1` = prefer dark -> `true`
 * - `2` = prefer light -> `false`
 * - `0` = no preference -> fall back to `gtk-theme` name heuristic if available, else `false`
 * - unknown / missing -> `null` (defer to Compose's `isSystemInDarkTheme()`).
 */
internal fun resolvePortalDarkTheme(
    colorScheme: Any?,
    gtkThemeName: String? = null,
): Boolean? =
    when ((colorScheme as? Number)?.toLong()) {
        1L -> true
        2L -> false
        0L -> gtkThemeName?.contains("dark", ignoreCase = true) ?: false
        else -> null
    }

/**
 * Observes `org.freedesktop.portal.Settings` on Linux so Follow System tracks
 * GNOME 42+ / Ubuntu / KDE Plasma dark-mode toggles live (Skiko's built-in
 * `isSystemInDarkTheme()` on Linux does not track `color-scheme`).
 */
internal class LinuxSystemThemeMonitor(
    busFactory: () -> GioSessionBus = { GioSessionBus() },
) : SystemDarkSource,
    AutoCloseable {

    private val logger = KotlinLogging.logger {}
    private val closed = AtomicBoolean(false)
    private val lifecycle = Any()
    private val mutableIsDark = MutableStateFlow<Boolean?>(null)
    private var bus: GioSessionBus? = null

    @Volatile
    private var lastColorScheme: Any? = null

    @Volatile
    private var lastGtkTheme: String? = null

    override val isDark: StateFlow<Boolean?> = mutableIsDark.asStateFlow()

    init {
        Thread({
            try {
                if (closed.get()) return@Thread
                val candidate = busFactory()
                val started =
                    synchronized(lifecycle) {
                        if (closed.get()) {
                            false
                        } else {
                            bus = candidate
                            true
                        }
                    }
                if (!started) {
                    candidate.close()
                    return@Thread
                }
                refreshInitial(candidate)
                candidate
                    .subscribe(
                        iface = PORTAL_SETTINGS_INTERFACE,
                        member = "SettingChanged",
                        arg0 = PORTAL_APPEARANCE_NAMESPACE,
                    ) { _, values ->
                        if (values.size >= 3 &&
                            values[0] == PORTAL_APPEARANCE_NAMESPACE &&
                            values[1] == PORTAL_COLOR_SCHEME_KEY
                        ) {
                            lastColorScheme = values[2]
                            publishResolved()
                        }
                    }.get(3, TimeUnit.SECONDS)
                candidate
                    .subscribe(
                        iface = PORTAL_SETTINGS_INTERFACE,
                        member = "SettingChanged",
                        arg0 = GNOME_INTERFACE_NAMESPACE,
                    ) { _, values ->
                        if (values.size >= 3 &&
                            values[0] == GNOME_INTERFACE_NAMESPACE &&
                            values[1] == GNOME_GTK_THEME_KEY
                        ) {
                            lastGtkTheme = values[2] as? String
                            publishResolved()
                        }
                    }.get(3, TimeUnit.SECONDS)
            } catch (error: Throwable) {
                logger.debug(error) { "Linux portal color-scheme monitor unavailable; falling back to Compose default" }
                closeBus()
            }
        }, "NemessixPaste-linux-theme").apply {
            isDaemon = true
            start()
        }
    }

    private fun refreshInitial(activeBus: GioSessionBus) {
        lastGtkTheme =
            runCatching {
                activeBus
                    .call(
                        PORTAL_SETTINGS_INTERFACE,
                        "Read",
                        "('$GNOME_INTERFACE_NAMESPACE', '$GNOME_GTK_THEME_KEY')",
                    ).get(3, TimeUnit.SECONDS)
                    .firstOrNull() as? String
            }.getOrNull()
        lastColorScheme =
            runCatching {
                activeBus
                    .call(
                        PORTAL_SETTINGS_INTERFACE,
                        "Read",
                        "('$PORTAL_APPEARANCE_NAMESPACE', '$PORTAL_COLOR_SCHEME_KEY')",
                    ).get(3, TimeUnit.SECONDS)
                    .firstOrNull()
            }.getOrNull()
        publishResolved()
    }

    private fun publishResolved() {
        val resolved = resolvePortalDarkTheme(lastColorScheme, lastGtkTheme)
        synchronized(lifecycle) {
            if (!closed.get()) {
                mutableIsDark.value = resolved
            }
        }
    }

    override fun close() {
        if (closed.compareAndSet(false, true)) {
            closeBus()
        }
    }

    private fun closeBus() {
        val active =
            synchronized(lifecycle) {
                val result = bus
                bus = null
                result
            }
        runCatching { active?.close() }
    }
}

internal fun createDesktopSystemDarkSource(
    platform: Platform,
    linuxFactory: () -> SystemDarkSource = { LinuxSystemThemeMonitor() },
): SystemDarkSource = if (platform.isLinux()) linuxFactory() else NoSystemDarkSource
