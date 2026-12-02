package com.destroyedteam.nemessixpaste.platform.linux

import com.destroyedteam.nemessixpaste.app.AppName
import io.github.oshai.kotlinlogging.KotlinLogging
import java.awt.Toolkit

/**
 * Sets OpenJDK's X11 `WM_CLASS` (`awtAppClassName`) before any AWT/Compose
 * window peer is created.
 *
 * Without this, Kotlin/Compose entry points report `WM_CLASS = java-lang-Thread`
 * on X11/XWayland, breaking desktop-entry `StartupWMClass=NemessixPaste` dock
 * matching, window-source filtering, and compositor companion matching.
 */
internal object LinuxAwtIdentity {

    private val logger = KotlinLogging.logger {}

    fun configureAppClassName(
        appClassName: String = AppName,
        toolkitProvider: () -> Toolkit = Toolkit::getDefaultToolkit,
    ): Boolean =
        runCatching {
            val toolkit = toolkitProvider()
            if (toolkit.javaClass.name != "sun.awt.X11.XToolkit") {
                return false
            }
            val field = toolkit.javaClass.getDeclaredField("awtAppClassName")
            field.isAccessible = true
            field.set(toolkit, appClassName)
            logger.debug { "Configured Linux AWT WM_CLASS to $appClassName" }
            true
        }.onFailure { e ->
            logger.warn(e) { "Could not configure Linux AWT WM_CLASS to $appClassName" }
        }.getOrDefault(false)
}
