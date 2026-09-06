package com.destroyedteam.nemessixpaste.ui.theme

import androidx.compose.runtime.staticCompositionLocalOf
import com.destroyedteam.nemessixpaste.platform.Platform
import com.destroyedteam.nemessixpaste.platform.macos.MacAppUtils
import com.destroyedteam.nemessixpaste.platform.windows.api.User32
import com.destroyedteam.nemessixpaste.utils.ioDispatcher
import com.sun.jna.ptr.IntByReference
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/** Whether motion inside the bottom recall shelf should be reduced. */
val LocalSearchShelfReducedMotion = staticCompositionLocalOf { false }

internal const val REDUCE_MOTION_SYSTEM_PROPERTY = "nemessixpaste.reduceMotion"

internal fun parseReducedMotionOverride(value: String?): Boolean? =
    when (value?.trim()?.lowercase()) {
        "1", "true", "yes", "on" -> true
        "0", "false", "no", "off" -> false
        else -> null
    }

internal fun parseDesktopBoolean(value: String?): Boolean? =
    when (value?.trim()?.trim('\'', '"')?.lowercase()) {
        "1", "true", "yes", "on" -> true
        "0", "false", "no", "off" -> false
        else -> null
    }

internal fun interface ReducedMotionPreferenceReader {
    fun read(): Boolean?
}

internal class DesktopReducedMotionPreferenceReader(
    private val platform: Platform,
    private val systemProperty: (String) -> String? = System::getProperty,
    private val macReducedMotion: () -> Boolean? = {
        runCatching { MacAppUtils.isReduceMotionEnabled() }.getOrNull()
    },
    private val windowsAnimationsEnabled: () -> Boolean? = ::readWindowsAnimationsEnabled,
    private val commandRunner: (List<String>) -> String? = ::runPreferenceCommand,
) : ReducedMotionPreferenceReader {

    override fun read(): Boolean? {
        parseReducedMotionOverride(systemProperty(REDUCE_MOTION_SYSTEM_PROPERTY))?.let { return it }

        return when {
            platform.isMacos() -> macReducedMotion()
            platform.isWindows() -> windowsAnimationsEnabled()?.not()
            platform.isLinux() -> readLinuxPreference()
            else -> null
        }
    }

    private fun readLinuxPreference(): Boolean? {
        val animationSchemas =
            listOf(
                "org.gnome.desktop.interface",
                "org.cinnamon.desktop.interface",
            )
        animationSchemas.forEach { schema ->
            parseDesktopBoolean(commandRunner(listOf("gsettings", "get", schema, "enable-animations")))
                ?.let { animationsEnabled -> return !animationsEnabled }
        }

        listOf("kreadconfig6", "kreadconfig5").forEach { executable ->
            commandRunner(
                listOf(
                    executable,
                    "--file",
                    "kdeglobals",
                    "--group",
                    "KDE",
                    "--key",
                    "AnimationDurationFactor",
                ),
            )?.trim()?.toDoubleOrNull()?.let { durationFactor ->
                return durationFactor <= 0.0
            }
        }
        return null
    }
}

class DesktopReducedMotionDetector internal constructor(
    private val reader: ReducedMotionPreferenceReader,
    private val dispatcher: CoroutineDispatcher = ioDispatcher,
) {
    private val _reducedMotion = MutableStateFlow(false)

    val reducedMotion: StateFlow<Boolean> = _reducedMotion.asStateFlow()

    /** Refreshes at startup and whenever the shelf is shown so OS changes are observed. */
    suspend fun refresh() {
        val reduced = withContext(dispatcher) { reader.read() } ?: return
        _reducedMotion.value = reduced
    }
}

private fun readWindowsAnimationsEnabled(): Boolean? =
    runCatching {
        val animationsEnabled = IntByReference()
        if (
            User32.INSTANCE.SystemParametersInfoW(
                SPI_GETCLIENTAREAANIMATION,
                0,
                animationsEnabled.pointer,
                0,
            )
        ) {
            animationsEnabled.value != 0
        } else {
            null
        }
    }.getOrNull()

private fun runPreferenceCommand(command: List<String>): String? =
    runCatching {
        val process =
            ProcessBuilder(command)
                .redirectErrorStream(true)
                .start()
        if (!process.waitFor(PREFERENCE_COMMAND_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
            process.destroyForcibly()
            return null
        }
        process.inputStream
            .bufferedReader()
            .use { it.readText() }
            .takeIf { process.exitValue() == 0 }
    }.getOrNull()

private const val SPI_GETCLIENTAREAANIMATION = 0x1042
private const val PREFERENCE_COMMAND_TIMEOUT_MS = 500L
