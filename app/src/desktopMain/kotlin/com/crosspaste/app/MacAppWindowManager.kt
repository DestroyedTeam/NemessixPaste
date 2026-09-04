package com.crosspaste.app

import androidx.compose.ui.awt.ComposeWindow
import com.crosspaste.config.DesktopConfigManager
import com.crosspaste.listener.ShortcutKeys
import com.crosspaste.listener.ShortcutKeysListener
import com.crosspaste.path.UserDataPathProvider
import com.crosspaste.platform.macos.MacAppUtils
import com.crosspaste.platform.macos.MacPasteUtils
import com.crosspaste.utils.getSystemProperty
import com.sun.jna.Pointer
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.milliseconds

class MacAppWindowManager(
    private val appInfo: AppInfo,
    appSize: DesktopAppSize,
    private val lazyConfigManager: Lazy<DesktopConfigManager>,
    lazyShortcutKeys: Lazy<ShortcutKeys>,
    private val lazyShortcutKeysListener: Lazy<ShortcutKeysListener>,
    private val userDataPathProvider: UserDataPathProvider,
) : DesktopAppWindowManager(appSize) {

    private val searchWindowFocusCoordinator = MacWindowFocusCoordinator()

    private val crosspasteBundleID = getSystemProperty().get("mac.bundleID")

    init {
        // Re-apply the Dock icon policy immediately when the setting is toggled
        // while the main window is open (the toggle lives in the main window).
        // setDockIconVisibility only switches the activation policy — it must not
        // touch window visibility or focus, so a toggle racing a window hide can
        // never re-show the window.
        ioScope.launch {
            lazyConfigManager.value.config
                .map { it.showDockIcon }
                .distinctUntilChanged()
                .collect { showDockIcon ->
                    if (getCurrentMainWindowInfo().show) {
                        MacAppUtils.setDockIconVisibility(showDockIcon)
                    }
                }
        }
    }

    // The Dock icon is a pure function of "main window visible && setting enabled",
    // independent of which window is being focused
    private fun showDockIcon(mainWindowVisible: Boolean): Boolean =
        mainWindowVisible && lazyConfigManager.value.config.value.showDockIcon

    private var prevMacAppInfo: MutableStateFlow<MacAppInfo?> = MutableStateFlow(null)

    private val macPasteUtils: MacPasteUtils by lazy { MacPasteUtils(lazyShortcutKeys.value) }

    override fun getPrevAppName(): Flow<String?> =
        prevMacAppInfo.map { appInfo ->
            appInfo?.localizedName
        }

    override fun getCurrentActiveAppName(): String? =
        runCatching {
            MacAppUtils.getCurrentActiveAppInfo()?.let {
                createMacAppInfo(info = it)?.let { macAppInfo ->
                    ioScope.launch {
                        saveImagePathByApp(macAppInfo.bundleIdentifier, macAppInfo.localizedName)
                    }
                    macAppInfo.localizedName
                }
            }
        }.getOrElse { e ->
            logger.error(e) { "Failed to get current active app name" }
            null
        }

    override fun getRunningAppNames(): List<String> =
        runCatching {
            MacAppUtils
                .getRunningApplications()
                .map { (bundleId, name) ->
                    ioScope.launch { saveImagePathByApp(bundleId, name) }
                    name
                }.distinct()
                .sorted()
        }.getOrElse { e ->
            logger.error(e) { "Failed to get running applications" }
            emptyList()
        }

    private fun createMacAppInfo(info: String): MacAppInfo? {
        val result = info.split("\n", limit = 2)
        if (result.size == 2) {
            val bundleIdentifier = result[0]
            val localizedName = result[1]
            return MacAppInfo(bundleIdentifier, localizedName)
        }
        return null
    }

    @Synchronized
    private fun saveImagePathByApp(
        bundleIdentifier: String,
        localizedName: String,
    ) {
        runCatching {
            val appImagePath = userDataPathProvider.resolveIconPath(appInfo.appInstanceId, localizedName)
            if (!appImagePath.toFile().exists()) {
                MacAppUtils.saveAppIcon(bundleIdentifier, appImagePath.toString())
            }
        }.onFailure { e ->
            logger.warn(e) { "Failed to save app icon for $localizedName ($bundleIdentifier)" }
        }
    }

    override fun startWindowService() {
        // do nothing
    }

    override fun stopWindowService() {
        // do nothing
    }

    override fun saveCurrentActiveAppInfo() {
        MacAppUtils.getCurrentActiveAppInfo()?.let {
            createMacAppInfo(it)?.let { macAppInfo ->
                if (macAppInfo.bundleIdentifier != crosspasteBundleID) {
                    prevMacAppInfo.value = macAppInfo
                    logger.info { "save prevAppName $macAppInfo" }
                }
            }
        }
    }

    override suspend fun focusMainWindow(windowTrigger: WindowTrigger) {
        MacAppUtils.bringToFront(mainWindowTitle, showDockIcon(mainWindowVisible = true))
    }

    override suspend fun hideMainWindowAndPaste(preparePaste: suspend () -> Boolean) {
        logger.info { "unActive main window" }
        val toPaste = preparePaste()
        val prevAppId = prevMacAppInfo.value?.bundleIdentifier ?: ""
        if (toPaste) {
            lazyShortcutKeysListener.value.beginPasteSuppression(
                ShortcutKeysListener.PASTE_INJECTION_SUPPRESS_TIMEOUT,
            )
            val pair = macPasteUtils.getPasteMemory()
            MacAppUtils.mainToBackAndPaste(
                prevAppId,
                pair.first,
                pair.second,
            )
        } else {
            MacAppUtils.mainToBack(prevAppId)
        }
        hideMainWindow()
    }

    override suspend fun focusSearchWindow(windowTrigger: WindowTrigger): Boolean {
        val result =
            searchWindowFocusCoordinator.focus(
                acquireReadyTarget = ::getReadySearchWindow,
                requestNativeFocus = { target ->
                    // Recheck the owned AWT peer immediately before crossing the JNA boundary.
                    // The Compose window reference in target keeps the NSWindow alive for the
                    // duration of the synchronous native confirmation.
                    if (!getCurrentSearchWindowInfo().show || !target.window.isDisplayable) {
                        0
                    } else {
                        MacAppUtils.bringWindowToFront(
                            target.pointer,
                            showDockIcon(getCurrentMainWindowInfo().show),
                        )
                    }
                },
            )

        logSearchWindowFocus(windowTrigger, result)
        return result.focused
    }

    override suspend fun focusBubbleWindow() {
        MacAppUtils.bringToFront(bubbleWindowTitle, showDockIcon(getCurrentMainWindowInfo().show))
    }

    override suspend fun hideSearchWindowAndRestoreFocus() {
        val prevAppId = prevMacAppInfo.value?.bundleIdentifier ?: ""
        MacAppUtils.searchToBack(prevAppId)
        hideSearchWindow()
    }

    override suspend fun hideSearchWindowAndPaste(
        size: Int,
        preparePaste: suspend (Int) -> Boolean,
    ) {
        logger.info { "unActive search window" }
        val toPaste = preparePaste(0)
        val prevAppId = prevMacAppInfo.value?.bundleIdentifier ?: ""
        if (toPaste) {
            lazyShortcutKeysListener.value.beginPasteSuppression(
                ShortcutKeysListener.PASTE_INJECTION_SUPPRESS_TIMEOUT,
            )
            val pair = macPasteUtils.getPasteMemory()
            MacAppUtils.searchToBackAndPaste(
                prevAppId,
                pair.first,
                pair.second,
            )
            for (i in 1 until size) {
                delay(1000.milliseconds)
                if (preparePaste(i)) {
                    toPaste()
                }
            }
        } else {
            MacAppUtils.searchToBack(prevAppId)
        }
        hideSearchWindow()
    }

    override suspend fun toPaste() {
        lazyShortcutKeysListener.value.beginPasteSuppression(
            ShortcutKeysListener.PASTE_INJECTION_SUPPRESS_TIMEOUT,
        )
        macPasteUtils.simulatePasteCommand()
    }

    private fun getReadySearchWindow(): MacNativeWindowTarget? =
        runCatching {
            if (!getCurrentSearchWindowInfo().show) {
                return@runCatching null
            }
            val window = searchComposeWindow ?: return@runCatching null
            if (!window.isDisplayable) {
                return@runCatching null
            }

            val handle = window.windowHandle
            if (handle == 0L) {
                null
            } else {
                MacNativeWindowTarget(window, Pointer(handle))
            }
        }.getOrNull()

    private fun logSearchWindowFocus(
        windowTrigger: WindowTrigger,
        result: MacWindowFocusResult,
    ) {
        val attemptSummary =
            result.attempts.mapIndexed { index, attempt ->
                val requestMillis = attempt.nativeRequestNanos?.toMillisecondsText() ?: "not-run"
                val status = attempt.nativeStatus?.toString() ?: "none"
                val failure = attempt.failure?.javaClass?.simpleName ?: "none"
                "#${index + 1}{readyMs=${attempt.readinessNanos.toMillisecondsText()}," +
                    "nativeMs=$requestMillis,status=$status,error=$failure}"
            }

        val message = {
            "macOS search focus confirmed=${result.focused}, trigger=$windowTrigger, " +
                "attempts=${attemptSummary.joinToString()}, " +
                "retryDelayMs=${result.retryDelayNanos.toMillisecondsText()}, " +
                "totalMs=${result.totalNanos.toMillisecondsText()}"
        }
        val nativeFailure = result.attempts.firstNotNullOfOrNull { it.failure }

        when {
            nativeFailure != null -> logger.warn(nativeFailure, message)
            result.focused -> logger.info(message)
            else -> logger.warn(message)
        }
    }

    private fun Long.toMillisecondsText(): String {
        val wholeMillis = this / NANOS_PER_MILLISECOND
        val hundredths = this % NANOS_PER_MILLISECOND / 10_000L
        return "$wholeMillis.${hundredths.toString().padStart(2, '0')}"
    }

    private companion object {
        const val NANOS_PER_MILLISECOND: Long = 1_000_000L
    }
}

private data class MacNativeWindowTarget(
    val window: ComposeWindow,
    val pointer: Pointer,
)

private data class MacAppInfo(
    val bundleIdentifier: String,
    val localizedName: String,
) {

    override fun toString(): String = "MacAppInfo(bundleIdentifier='$bundleIdentifier', localizedName='$localizedName')"
}
