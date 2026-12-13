package com.destroyedteam.nemessixpaste.app

import com.destroyedteam.nemessixpaste.config.DesktopConfigManager
import com.destroyedteam.nemessixpaste.paste.PasteboardCommit
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.time.Duration.Companion.milliseconds

class TestWindowManager(
    appSize: DesktopAppSize,
    private val mockOS: MockOS,
    lazyConfigManager: Lazy<DesktopConfigManager>? = null,
) : DesktopAppWindowManager(appSize, lazyConfigManager) {

    private var prevApp: MutableStateFlow<String?> = MutableStateFlow(null)

    var pasterId: Int = 0

    var interactive: Boolean = true

    override fun canHandleUserInteraction(): Boolean = interactive

    var searchFocusRestoreCount: Int = 0
        private set

    override fun getPrevAppName(): Flow<String?> = prevApp

    override fun getCurrentActiveAppName(): String? = mockOS.currentApp

    override fun getRunningAppNames(): List<String> = emptyList()

    override fun startWindowService() {}

    override fun stopWindowService() {}

    override fun saveCurrentActiveAppInfo() {
    }

    override suspend fun focusMainWindow(windowTrigger: WindowTrigger) {}

    override suspend fun focusSearchWindow(windowTrigger: WindowTrigger): Boolean = true

    override suspend fun focusBubbleWindow() {}

    override suspend fun hideSearchWindowAndRestoreFocus() {
        searchFocusRestoreCount++
        bringToBack(toPaste = false)
        hideSearchWindow()
    }

    fun saveActiveAppInfo(appName: String?) {
        if (mockOS.currentApp != "NemessixPaste") {
            prevApp.value = mockOS.currentApp
        }
        mockOS.currentApp = appName
    }

    override suspend fun hideMainWindowAndPaste(preparePaste: suspend () -> Boolean) {
        val toPaste = preparePaste()
        bringToBack(toPaste)
        this@TestWindowManager.hideMainWindow()
    }

    override suspend fun hideSearchWindowAndPaste(
        size: Int,
        preparePaste: suspend (Int, PasteboardCommit) -> Boolean,
    ) {
        val toPaste = preparePaste(0, PasteboardCommit.IMMEDIATE)
        bringToBack(toPaste)
        for (i in 1 until size) {
            delay(1000.milliseconds)
            if (preparePaste(i, PasteboardCommit.IMMEDIATE)) {
                toPaste()
            }
        }
        hideSearchWindow()
    }

    private suspend fun bringToBack(toPaste: Boolean) {
        mockOS.currentApp = prevApp.value
        if (toPaste) {
            toPaste()
        }
    }

    override suspend fun toPaste() {
        pasterId++
    }
}

class MockOS(
    var currentApp: String? = null,
)
