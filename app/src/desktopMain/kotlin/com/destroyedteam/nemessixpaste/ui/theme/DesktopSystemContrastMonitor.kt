package com.destroyedteam.nemessixpaste.ui.theme

import com.destroyedteam.nemessixpaste.platform.Platform
import com.destroyedteam.nemessixpaste.platform.windows.WindowsSystemContrastBackend
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicBoolean

/** [observe] owns its event loop. Implementations must allow close before or during observe. */
internal interface SystemContrastBackend : AutoCloseable {
    fun observe(publish: (SystemContrastPalette?) -> Unit)
}

/** Native libraries are initialized on this worker, never on a Compose or shortcut thread. */
internal class DesktopSystemContrastMonitor(
    backendFactory: () -> SystemContrastBackend,
) : SystemContrastSource,
    AutoCloseable {
    private val logger = KotlinLogging.logger {}
    private val closed = AtomicBoolean(false)
    private val mutablePalette = MutableStateFlow<SystemContrastPalette?>(null)
    private val lifecycle = Any()
    private var backend: SystemContrastBackend? = null

    override val palette: StateFlow<SystemContrastPalette?> = mutablePalette.asStateFlow()

    private val worker =
        Thread({
            try {
                if (!closed.get()) {
                    val candidate = backendFactory()
                    val started =
                        synchronized(lifecycle) {
                            if (closed.get()) {
                                false
                            } else {
                                backend = candidate
                                true
                            }
                        }
                    if (started) {
                        candidate.observe { snapshot ->
                            // MutableStateFlow suppresses duplicates but not same-flag palette changes.
                            synchronized(lifecycle) {
                                if (!closed.get()) mutablePalette.value = snapshot
                            }
                        }
                    } else {
                        candidate.close()
                    }
                }
            } catch (error: Exception) {
                logger.warn(error) { "System contrast listener stopped; retaining the last complete color snapshot" }
            } finally {
                closeBackend()
            }
        }, "NemessixPaste-system-contrast").apply {
            isDaemon = true
            start()
        }

    override fun close() {
        if (closed.compareAndSet(false, true)) {
            closeBackend()
        }
    }

    private fun closeBackend() {
        val active =
            synchronized(lifecycle) {
                val result = backend
                backend = null
                result
            }
        active?.close()
    }
}

internal fun createDesktopSystemContrastSource(
    platform: Platform,
    windowsFactory: () -> SystemContrastSource = { DesktopSystemContrastMonitor(::WindowsSystemContrastBackend) },
): SystemContrastSource = if (platform.isWindows()) windowsFactory() else NoSystemContrastSource
