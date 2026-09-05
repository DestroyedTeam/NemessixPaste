package com.destroyedteam.nemessixpaste.app

import com.destroyedteam.nemessixpaste.notification.MessageType
import com.destroyedteam.nemessixpaste.notification.NotificationManager
import com.destroyedteam.nemessixpaste.ui.base.UISupport
import com.destroyedteam.nemessixpaste.utils.ioDispatcher
import com.destroyedteam.nemessixpaste.utils.namedScope
import dev.hydraulic.conveyor.control.SoftwareUpdateController
import io.github.oshai.kotlinlogging.KotlinLogging
import io.github.z4kn4fein.semver.Version
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit
import javax.swing.SwingUtilities

class DesktopAppUpdateService(
    appInfo: AppInfo,
    private val appUrls: AppUrls,
    private val uiSupport: UISupport,
    private val notificationManager: NotificationManager,
    private val metadataFetcher: UpdateMetadataFetcher,
    private val windowsZipUpdater: WindowsZipUpdater,
    private val appWindowManager: DesktopAppWindowManager,
) : AppUpdateService {

    private val logger = KotlinLogging.logger {}

    private val controller: SoftwareUpdateController? = SoftwareUpdateController.getInstance()

    private val coroutineScope = namedScope(ioDispatcher, "DesktopAppUpdateService")

    private val _currentVersion: MutableStateFlow<Version> =
        MutableStateFlow(
            Version.parse(appInfo.appVersion),
        )

    override val currentVersion: StateFlow<Version> = _currentVersion

    private val _lastVersion: MutableStateFlow<Version?> = MutableStateFlow(null)

    override val lastVersion: StateFlow<Version?> = _lastVersion

    private var checkUpdate: Job? = null

    private fun startPeriodicUpdateCheck(): Job =
        coroutineScope.launch {
            while (true) {
                checkForUpdate()
                delay(TimeUnit.HOURS.toMillis(2))
            }
        }

    override suspend fun checkForUpdate() {
        _lastVersion.value = readLastVersion()
    }

    override fun existNewVersion(): Flow<Boolean> =
        combine(currentVersion, lastVersion) { current, last ->
            last?.let { it > current } == true
        }

    override fun start() {
        if (windowsZipUpdater.releaseFeedConfigured) {
            checkUpdate = startPeriodicUpdateCheck()
        } else {
            logger.info { "Update checks are disabled: no NemessixPaste release feed is published." }
        }
    }

    override fun stop() {
        checkUpdate?.cancel()
    }

    override fun tryTriggerUpdate() {
        val hasNewVersion = lastVersion.value?.let { it > currentVersion.value } ?: false

        if (!hasNewVersion) {
            notificationManager.sendNotification(
                title = { it.getText("no_new_version_available") },
                messageType = MessageType.Info,
            )
            return
        }

        when (windowsZipUpdater.channel) {
            // Reserved for a future fork-owned Store identity. Never deep-link to
            // NemessixPaste's Store product from a NemessixPaste build.
            WindowsUpdateChannel.STORE -> {
                notificationManager.sendNotification(
                    title = { it.getText("new_version_available") },
                    messageType = MessageType.Info,
                )
                uiSupport.openNemessixPasteWebInBrowser()
            }
            // Portable zip: re-arm and surface the blocking update dialog in the main
            // window; the user confirms the download there. A manual check never starts
            // the download on its own.
            WindowsUpdateChannel.PORTABLE_ZIP -> {
                windowsZipUpdater.resetUpdatePrompt()
                appWindowManager.showMainWindow(WindowTrigger.MENU)
            }
            // Conveyor installer (Windows) handles its own UI; non-Windows falls
            // through to Conveyor's Sparkle controller, then the browser.
            else -> {
                val updateTriggered = controller?.tryTriggerUpdateUI() ?: false
                if (!updateTriggered) {
                    uiSupport.openNemessixPasteWebInBrowser(path = "download")
                }
            }
        }
    }

    private fun SoftwareUpdateController.tryTriggerUpdateUI(): Boolean =
        try {
            var result = false
            val trigger =
                Runnable {
                    result =
                        when (canTriggerUpdateCheckUI()) {
                            SoftwareUpdateController.Availability.AVAILABLE -> {
                                triggerUpdateCheckUI()
                                true
                            }
                            else -> {
                                logger.warn {
                                    "SoftwareUpdateController is not available, cannot trigger update check UI"
                                }
                                false
                            }
                        }
                }
            // Conveyor requires the trigger to run on the EDT, but the menu click that
            // gets us here already runs there — invokeAndWait from the EDT throws
            // java.lang.Error, which the catch below would not even see.
            if (SwingUtilities.isEventDispatchThread()) {
                trigger.run()
            } else {
                SwingUtilities.invokeAndWait(trigger)
            }
            result
        } catch (e: Throwable) {
            logger.error(e) { "Failed to trigger update check UI" }
            false
        }

    private suspend fun readLastVersion(): Version? {
        // Honor the portable-zip updater's test override (NEMESSIXPASTE_UPDATE_BASE_URL):
        // a test bucket advertising a newer version then drives the "new version
        // available" banner too, and that base stays the single source (no
        // an upstream fallback). Normal builds remain disabled until the fork publishes
        // its own complete release feed.
        val override = windowsZipUpdater.overrideMetadataUrl
        if (!windowsZipUpdater.releaseFeedConfigured) return null
        return metadataFetcher
            .fetchLatest(
                metadataPropertiesUrl = override ?: appUrls.checkMetadataUrl,
                versionApiUrl =
                    if (override != null) {
                        null
                    } else {
                        DesktopAppUrls.versionApiUrl.takeIf { it.isNotBlank() }
                    },
            )?.let { Version.parse(it.version) }
    }
}
