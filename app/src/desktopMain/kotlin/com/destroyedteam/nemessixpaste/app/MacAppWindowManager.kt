package com.destroyedteam.nemessixpaste.app

import androidx.compose.ui.awt.ComposeWindow
import com.destroyedteam.nemessixpaste.config.DesktopConfigManager
import com.destroyedteam.nemessixpaste.listener.ShortcutKeys
import com.destroyedteam.nemessixpaste.listener.ShortcutKeysListener
import com.destroyedteam.nemessixpaste.paste.PasteData
import com.destroyedteam.nemessixpaste.paste.PasteboardCommit
import com.destroyedteam.nemessixpaste.path.UserDataPathProvider
import com.destroyedteam.nemessixpaste.platform.macos.MacAppUtils
import com.destroyedteam.nemessixpaste.platform.macos.MacCapturedFocusTarget
import com.destroyedteam.nemessixpaste.platform.macos.MacFocusRestoreStatus
import com.destroyedteam.nemessixpaste.platform.macos.MacPasteUtils
import com.destroyedteam.nemessixpaste.platform.macos.MacSearchPasteRequestSource
import com.destroyedteam.nemessixpaste.platform.macos.MacSearchPasteStatus
import com.destroyedteam.nemessixpaste.platform.macos.NexusDroidInterop
import com.destroyedteam.nemessixpaste.platform.macos.NexusDroidInteropPayload
import com.destroyedteam.nemessixpaste.platform.macos.NexusDroidInteropResult
import com.destroyedteam.nemessixpaste.utils.GlobalCoroutineScope.mainCoroutineDispatcher
import com.destroyedteam.nemessixpaste.utils.getSystemProperty
import com.destroyedteam.nemessixpaste.utils.ioDispatcher
import com.destroyedteam.nemessixpaste.utils.mainDispatcher
import com.github.kwhat.jnativehook.keyboard.NativeKeyEvent
import com.sun.jna.Memory
import com.sun.jna.Pointer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume
import kotlin.time.Duration.Companion.milliseconds

internal data class MacDockIconRequest(
    val showDockIcon: Boolean,
    val preserveActivation: Boolean,
)

/**
 * Computes the one native Dock-policy request for each main-window/config transition.
 *
 * The initial hidden state is intentionally silent: LSUIElement already starts the app as an
 * accessory app, so startup must not flash the Dock or activate an app with no visible window.
 */
internal class MacDockIconPolicy {
    private data class State(
        val mainWindowVisible: Boolean,
        val configShowDockIcon: Boolean,
    )

    private var previous: State? = null

    @Synchronized
    fun next(
        mainWindowVisible: Boolean,
        configShowDockIcon: Boolean,
    ): MacDockIconRequest? {
        val current = State(mainWindowVisible, configShowDockIcon)
        val before = previous
        previous = current
        if (before == null) return null

        val mainWindowChanged = before.mainWindowVisible != mainWindowVisible
        val configChanged = before.configShowDockIcon != configShowDockIcon
        if (!mainWindowChanged && (!configChanged || !mainWindowVisible)) return null

        return MacDockIconRequest(
            showDockIcon = mainWindowVisible && configShowDockIcon,
            // Only a main-window hide is a non-preserving transition. Config changes while the
            // settings window is open must retain its focus even when demoting to .accessory.
            preserveActivation = mainWindowVisible || !before.mainWindowVisible,
        )
    }
}

class MacAppWindowManager(
    private val appInfo: AppInfo,
    appSize: DesktopAppSize,
    private val lazyConfigManager: Lazy<DesktopConfigManager>,
    lazyShortcutKeys: Lazy<ShortcutKeys>,
    private val lazyShortcutKeysListener: Lazy<ShortcutKeysListener>,
    private val userDataPathProvider: UserDataPathProvider,
) : DesktopAppWindowManager(appSize, lazyConfigManager) {

    private val searchWindowFocusCoordinator = MacWindowFocusCoordinator()
    private val searchWindowFocusOwnership = MacSearchWindowFocusOwnership()
    private val explicitSearchActionOwnership = MacExplicitSearchActionOwnership()
    private val dockIconPolicy = MacDockIconPolicy()
    private val accessibilityPromptCooldown =
        MacAccessibilityPromptCooldown(cooldownMillis = ACCESSIBILITY_PROMPT_COOLDOWN_MILLIS)
    private val searchWindowFocusStateLock = Any()
    private val searchClipboardPublicationLock = Any()
    private var ownedSearchDecision: Pair<Long, MacSearchPasteSession>? = null
    private val pendingSearchPasteRequest = AtomicReference<PendingSearchPasteRequest?>()
    private val capturedSearchFocusTarget =
        MacCapturedFocusTargetStore(
            bindNative = MacAppUtils::bindSearchFocusTarget,
            releaseNative = { token ->
                // Native registry release is exactly-once but never runs on AWT/Compose main.
                ioScope.launch { MacAppUtils.releaseSearchFocusTarget(token) }
                true
            },
        )

    private val nemessixpasteBundleID = getSystemProperty().get("mac.bundleID")

    init {
        // Installs a public NSWorkspace activation observer on AppKit main. Hotkey capture later
        // reads only its retained snapshot under a short native lock—never NSWorkspace/AX on AWT.
        ioScope.launch { MacAppUtils.startSearchFocusTargetMonitor() }
        // Keep the native activation policy derived from both inputs. Running this observer on
        // the same serialized main coroutine scope as show/hide calls preserves the tray's
        // hide-main-then-show-search ordering before requests enter AppKit's main queue.
        mainCoroutineDispatcher.launch {
            combine(
                mainWindowInfo
                    .map { it.show }
                    .distinctUntilChanged(),
                lazyConfigManager.value.config
                    .map { it.showDockIcon }
                    .distinctUntilChanged(),
            ) { mainWindowVisible, configShowDockIcon ->
                mainWindowVisible to configShowDockIcon
            }.collect { (mainWindowVisible, configShowDockIcon) ->
                dockIconPolicy.next(mainWindowVisible, configShowDockIcon)?.let { request ->
                    MacAppUtils.setDockIconVisibility(
                        showDockIcon = request.showDockIcon,
                        preserveActivation = request.preserveActivation,
                        mainWindowTitle = mainWindowTitle,
                    )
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
        capturedSearchFocusTarget.releaseAll()
    }

    override fun saveCurrentActiveAppInfo() {
        // The hotkey/AWT callback only swaps a JVM capture lease and schedules IO. Native monitor,
        // registry and AX work never run here. A null/self capture also fail-closes the prior target.
        val requestedAtEpochMillis = System.currentTimeMillis()
        val capture = capturedSearchFocusTarget.beginCapture()
        prevMacAppInfo.value = null
        ioScope.launch {
            val capturedTarget =
                runCatching {
                    MacAppUtils.captureSearchFocusTarget(
                        excludedBundleIdentifier = nemessixpasteBundleID,
                        requestedAtEpochMillis = requestedAtEpochMillis,
                    )
                }.getOrNull()
            val acceptedTarget =
                capturedTarget?.takeUnless { target ->
                    if (target.bundleIdentifier == nemessixpasteBundleID) {
                        MacAppUtils.releaseSearchFocusTarget(target.token)
                        true
                    } else {
                        false
                    }
                }
            capturedSearchFocusTarget.completeCapture(capture, acceptedTarget) { target ->
                val macAppInfo =
                    MacAppInfo(
                        bundleIdentifier = target.bundleIdentifier,
                        localizedName = target.localizedName,
                        processIdentifier = target.processIdentifier,
                    )
                prevMacAppInfo.value = macAppInfo
                logger.info {
                    "Captured previous app ${target.bundleIdentifier} " +
                        "pid=${target.processIdentifier} window=${target.windowIdentifier}"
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
            val hasAccessibility =
                withContext(ioDispatcher) { MacAppUtils.checkAccessibilityPermissions() }
            if (!hasAccessibility) {
                onAccessibilityPasteBlocked()
            } else {
                val previous = prevMacAppInfo.value
                val isAndroidEmulator =
                    previous != null &&
                        previous.processIdentifier > 0L &&
                        MacAppUtils.isAndroidEmulatorIdentifier(previous.bundleIdentifier)
                lazyShortcutKeysListener.value.beginPasteSuppression(
                    ShortcutKeysListener.PASTE_INJECTION_SUPPRESS_TIMEOUT,
                    overrideKeyCodes = if (isAndroidEmulator) ANDROID_EMULATOR_CTRL_V_KEY_CODES else null,
                )
                val pair = macPasteUtils.getPasteMemory()
                withContext(ioDispatcher) {
                    if (isAndroidEmulator) {
                        val ctrlV = Memory((2 * Int.SIZE_BYTES).toLong())
                        ctrlV.setInt(0, 59)
                        ctrlV.setInt(Int.SIZE_BYTES.toLong(), 9)
                        MacAppUtils.mainToBackAndPasteForProcess(
                            previous.processIdentifier,
                            ctrlV,
                            2,
                        )
                    } else if (previous != null &&
                        previous.processIdentifier > 0L &&
                        previous.bundleIdentifier.startsWith("unbundled.")
                    ) {
                        MacAppUtils.mainToBackAndPasteForProcess(
                            previous.processIdentifier,
                            pair.first,
                            pair.second,
                        )
                    } else {
                        MacAppUtils.mainToBackAndPaste(prevAppId, pair.first, pair.second)
                    }
                }
            }
        } else {
            val previous = prevMacAppInfo.value
            if (previous != null &&
                previous.processIdentifier > 0L &&
                (
                    MacAppUtils.isAndroidEmulatorIdentifier(previous.bundleIdentifier) ||
                        previous.bundleIdentifier.startsWith("unbundled.")
                )
            ) {
                MacAppUtils.mainToBackForProcess(previous.processIdentifier)
            } else {
                MacAppUtils.mainToBack(prevAppId)
            }
        }
        hideMainWindow()
    }

    internal fun createMainPasteActionWithInterop(
        pasteData: PasteData,
        preparePaste: suspend (PasteboardCommit) -> Boolean,
        onInteropDelivered: suspend () -> Unit = {},
    ): suspend () -> Unit = createMainPasteActionWithInterop({ pasteData }, preparePaste, onInteropDelivered)

    internal fun createMainPasteActionWithInterop(
        pasteDataProvider: () -> PasteData?,
        preparePaste: suspend (PasteboardCommit) -> Boolean,
        onInteropDelivered: suspend () -> Unit = {},
    ): suspend () -> Unit =
        action@{
            val previous = prevMacAppInfo.value
            val toPaste = previous?.processIdentifier?.let { processIdentifier -> processIdentifier > 0L } == true
            val isEmulator =
                previous?.let { MacAppUtils.isAndroidEmulatorIdentifier(it.bundleIdentifier) } == true
            val isUnbundled = previous?.bundleIdentifier?.startsWith("unbundled.") == true
            if (toPaste && isEmulator) {
                hideMainWindow()
                MacAppUtils.mainToBackForProcess(previous!!.processIdentifier)
                val payload =
                    withContext(ioDispatcher) {
                        pasteDataProvider()?.let { NexusDroidInterop.payloadFor(it, userDataPathProvider) }
                    }
                val delivered =
                    payload?.let {
                        withContext(ioDispatcher) {
                            NexusDroidInterop.deliver(previous.processIdentifier, it) ==
                                NexusDroidInteropResult.DELIVERED
                        }
                    } == true
                if (delivered) {
                    onInteropDelivered()
                    return@action
                }
                if (!preparePaste(PasteboardCommit.IMMEDIATE)) return@action
                val hasAccessibility =
                    withContext(ioDispatcher) { MacAppUtils.checkAccessibilityPermissions() }
                if (!hasAccessibility) {
                    onAccessibilityPasteBlocked()
                    return@action
                }
                val ctrlV = Memory((2 * Int.SIZE_BYTES).toLong())
                ctrlV.setInt(0, 59)
                ctrlV.setInt(Int.SIZE_BYTES.toLong(), 9)
                // The emulator receives Ctrl+V, never the configured Cmd+V: arm suppression for the
                // exact injected sequence so the synthetic events are recognized as ours.
                lazyShortcutKeysListener.value.beginPasteSuppression(
                    ShortcutKeysListener.PASTE_INJECTION_SUPPRESS_TIMEOUT,
                    overrideKeyCodes = ANDROID_EMULATOR_CTRL_V_KEY_CODES,
                )
                withContext(ioDispatcher) {
                    MacAppUtils.mainToBackAndPasteForProcess(previous.processIdentifier, ctrlV, 2)
                }
            } else {
                val prepared = preparePaste(PasteboardCommit.IMMEDIATE)
                if (prepared) {
                    val pair = macPasteUtils.getPasteMemory()
                    val hasAccessibility =
                        withContext(ioDispatcher) { MacAppUtils.checkAccessibilityPermissions() }
                    if (!hasAccessibility) {
                        onAccessibilityPasteBlocked()
                    } else {
                        lazyShortcutKeysListener.value.beginPasteSuppression(
                            ShortcutKeysListener.PASTE_INJECTION_SUPPRESS_TIMEOUT,
                        )
                        withContext(ioDispatcher) {
                            if (previous != null && previous.processIdentifier > 0L && isUnbundled) {
                                MacAppUtils.mainToBackAndPasteForProcess(
                                    previous.processIdentifier,
                                    pair.first,
                                    pair.second,
                                )
                            } else {
                                MacAppUtils.mainToBackAndPaste(
                                    previous?.bundleIdentifier ?: "",
                                    pair.first,
                                    pair.second,
                                )
                            }
                        }
                    }
                } else if (previous != null && previous.processIdentifier > 0L && isUnbundled) {
                    MacAppUtils.mainToBackForProcess(previous.processIdentifier)
                } else {
                    MacAppUtils.mainToBack(previous?.bundleIdentifier ?: "")
                }
                hideMainWindow()
            }
        }

    internal suspend fun activateSearchWindowFocusSession(generation: Long): Boolean {
        if (generation <= 0L) return false
        val captureId = capturedSearchFocusTarget.currentCaptureId()
        // Publish B before this coroutine can suspend behind a rich/file clipboard write owned by
        // A. The same short state lock serializes this tombstone with A installing a paste request.
        // It never contains clipboard or AppKit work.
        val requestAccepted =
            synchronized(searchWindowFocusStateLock) {
                if (!MacWindowFocusGenerationSource.request(generation)) {
                    false
                } else if (!MacAppUtils.activateWindowFocusGeneration(generation)) {
                    false
                } else {
                    val previousGeneration = searchWindowFocusCoordinator.currentGeneration()
                    if (previousGeneration > 0L && previousGeneration != generation) {
                        // Cancels A's Kotlin retry before B ever waits for clipboard publication.
                        // The native B watermark published above also makes any not-yet-run A
                        // bring/restore/paste closure fail closed without touching AppKit here.
                        searchWindowFocusCoordinator.cancelSession(previousGeneration)
                    }
                    if (ownedSearchDecision?.second?.generation != generation) ownedSearchDecision = null
                    explicitSearchActionOwnership.cancelBefore(generation)
                    abortPendingSearchPasteRequestBefore(generation)
                    true
                }
            }
        if (!requestAccepted) {
            capturedSearchFocusTarget.releaseCapture(captureId)
            MacAppUtils.retireWindowFocusGeneration(generation)
            withContext(mainDispatcher) {
                synchronized(searchWindowFocusStateLock) {
                    if (
                        MacWindowFocusGenerationSource.isLatestRequest(generation) &&
                        searchWindowFocusOwnership.current() != generation &&
                        getCurrentSearchWindowInfo().show
                    ) {
                        hideSearchWindow()
                    }
                }
            }
            return false
        }
        // Bind only already-available metadata, or stamp a pending capture with this generation.
        // Never await capture/AX/AppKit on the recall path: the visible shelf and its first focus
        // frame must not inherit a 75 ms timeout merely because an IO worker was cold or occupied.
        withContext(ioDispatcher) {
            capturedSearchFocusTarget.bind(
                generation = generation,
                expectedCaptureId = captureId,
            )
        }
        val orderingShowDockIcon = showDockIcon(getCurrentMainWindowInfo().show)
        val activated =
            withClipboardPublicationLinearized(
                lock = searchClipboardPublicationLock,
                dispatcher = ioDispatcher,
            ) {
                synchronized(searchWindowFocusStateLock) {
                    if (
                        searchWindowFocusCoordinator.currentGeneration() == generation &&
                        searchWindowFocusOwnership.current() == generation
                    ) {
                        return@synchronized true
                    }
                    val previousGeneration = searchWindowFocusCoordinator.currentGeneration()
                    if (!MacWindowFocusGenerationSource.commit(generation)) {
                        MacAppUtils.retireWindowFocusGeneration(generation)
                        return@synchronized false
                    }
                    // The native generation watermark was published before waiting for this
                    // clipboard linearization boundary. Enqueue one AppKit-main ordering turn now:
                    // any A restore already running finishes first, then this B focus wins.
                    if (
                        !MacAppUtils.enqueueSearchWindowFocusOrdering(
                            generation = generation,
                            windowTitle = searchWindowTitle,
                            showDockIcon = orderingShowDockIcon,
                        )
                    ) {
                        MacAppUtils.retireWindowFocusGeneration(generation)
                        return@synchronized false
                    }

                    searchWindowFocusOwnership.clearCurrent()
                    searchWindowFocusCoordinator.cancelCurrentSession()
                    if (previousGeneration > 0L && previousGeneration != generation) {
                        MacAppUtils.retireWindowFocusGeneration(previousGeneration)
                    }
                    searchWindowFocusOwnership.activate(generation)
                    searchWindowFocusCoordinator.activateSession(generation)
                    true
                }
            }

        if (!activated) {
            capturedSearchFocusTarget.releaseGeneration(generation)
            withContext(mainDispatcher) {
                synchronized(searchWindowFocusStateLock) {
                    // Only a generation that won the JVM watermark but failed native publication
                    // may close its still-visible shell. A stale composition must never hide B.
                    if (
                        MacWindowFocusGenerationSource.current() == generation &&
                        MacWindowFocusGenerationSource.isLatestRequest(generation) &&
                        searchWindowFocusOwnership.current() != generation &&
                        getCurrentSearchWindowInfo().show
                    ) {
                        hideSearchWindow()
                    }
                }
            }
        }
        return activated
    }

    internal fun cancelSearchWindowFocusSession(generation: Long): Boolean =
        synchronized(searchWindowFocusStateLock) {
            val cancelled = searchWindowFocusCoordinator.cancelSession(generation)
            val cleared = searchWindowFocusOwnership.clear(generation)
            // Explicit paste transfers visible-window ownership to an independent native paste
            // lease before hide. Its expected lost-focus/dispose callbacks must not cancel itself.
            if (cancelled || cleared) {
                explicitSearchActionOwnership.release(generation)
                abortPendingSearchPasteRequest(generation)
                capturedSearchFocusTarget.releaseGeneration(generation)
            }
            if (generation > 0L) {
                // Safe on AWT EDT: native retirement touches only the generation lock and never
                // waits for AppKit. A queued request observes the tombstone and fails closed.
                MacAppUtils.retireWindowFocusGeneration(generation)
            }
            cancelled || cleared
        }

    internal fun signalSearchWindowFocused(generation: Long): Boolean =
        synchronized(searchWindowFocusStateLock) {
            val signalled = searchWindowFocusCoordinator.signalWindowFocused(generation)
            if (signalled) {
                // Finish regular retries immediately, but preserve the one AppKit ordering turn
                // queued at generation activation. It is what makes B final if an A restore had
                // already crossed its check and was still inside NSRunningApplication.activate.
                MacAppUtils.completeWindowFocusGeneration(generation)
            }
            signalled
        }

    /**
     * Tombstones focus synchronously from AWT's lost-focus callback, without clearing the visible
     * owner. The later, IO-drained completion uses that owner as its generation guard before hide.
     */
    internal fun retireSearchWindowFocusSessionForPassiveLoss(generation: Long): Boolean =
        synchronized(searchWindowFocusStateLock) {
            val cancelled = searchWindowFocusCoordinator.cancelSession(generation)
            val passivelyRetired = searchWindowFocusOwnership.retirePassively(generation)
            if (passivelyRetired) {
                explicitSearchActionOwnership.release(generation)
                abortPendingSearchPasteRequest(generation)
                // Passive loss follows the user's newly selected focus owner. Drop the exact
                // captured target without activating it.
                capturedSearchFocusTarget.releaseGeneration(generation)
            }
            if (generation > 0L) {
                // This must happen before the callback returns: a timed-out bring request that has not
                // reached AppKit yet will now fail closed instead of reclaiming focus.
                MacAppUtils.retireWindowFocusGeneration(generation)
            }
            cancelled || passivelyRetired
        }

    /** Drains pre-retirement AppKit work, then passively hides only the still-owned generation. */
    internal suspend fun finishPassiveSearchWindowFocusLoss(generation: Long): Boolean =
        withContext(mainDispatcher) {
            completeRetiredNativeFocusGenerationBounded(
                generation = generation,
                drainNativeFocus = {
                    awaitNativeFocusDrain()
                },
                isActionCurrent = { ownsPassiveLoss(generation) },
                action = { hideSearchWindowIfOwned(generation, passivelyRetired = true) },
            )
        }

    override suspend fun focusSearchWindow(windowTrigger: WindowTrigger): Boolean =
        focusSearchWindowForSession(
            windowTrigger = windowTrigger,
            generation = searchWindowFocusCoordinator.currentGeneration(),
        )

    internal suspend fun focusSearchWindowForSession(
        windowTrigger: WindowTrigger,
        generation: Long,
    ): Boolean {
        if (generation <= 0L) return false

        val sessionCanFocus =
            withContext(mainDispatcher) {
                getCurrentSearchWindowInfo().show &&
                    MacWindowFocusGenerationSource.isLatestRequest(generation) &&
                    searchWindowFocusOwnership.current() == generation &&
                    searchWindowFocusCoordinator.currentGeneration() == generation
            }
        if (!sessionCanFocus) {
            searchWindowFocusCoordinator.cancelSession(generation)
            MacAppUtils.retireWindowFocusGeneration(generation)
            return false
        }

        return withContext(mainDispatcher) {
            val result =
                searchWindowFocusCoordinator.focus(
                    generation = generation,
                    // This callback stays on Dispatchers.Main/AWT. It is the only place that
                    // touches ComposeWindow state or obtains its native handle.
                    acquireReadyTarget = { getReadySearchWindow(generation) },
                    // StateFlow and the coordinator generation are safe to inspect from the IO
                    // worker immediately before a queued native request starts.
                    canRequestNativeFocus = {
                        getCurrentSearchWindowInfo().show &&
                            MacWindowFocusGenerationSource.isLatestRequest(generation) &&
                            searchWindowFocusCoordinator.currentGeneration() == generation
                    },
                    // MacNativeWindowTarget is an immutable EDT snapshot. This closure runs on
                    // the coordinator's IO dispatcher and never reads ComposeWindow properties.
                    requestNativeFocus = { target ->
                        MacAppUtils.bringWindowToFront(
                            target.pointer,
                            target.showDockIcon,
                            generation,
                            NATIVE_WINDOW_FOCUS_REQUEST_TIMEOUT_MILLIS,
                        )
                    },
                )

            logSearchWindowFocus(windowTrigger, result)
            when (result.completion) {
                MacWindowFocusCompletion.NATIVE_CONFIRMED,
                MacWindowFocusCompletion.WINDOW_FOCUS_SIGNAL,
                -> MacAppUtils.completeWindowFocusGeneration(generation)

                MacWindowFocusCompletion.CANCELLED -> MacAppUtils.retireWindowFocusGeneration(generation)
                // A timed-out JNA request or the activation-time ordering turn may still be queued
                // behind a busy AppKit main thread. Keep them generation-gated: hide/new recall
                // retires them synchronously, otherwise their eventual B focus is still legitimate.
                MacWindowFocusCompletion.EXHAUSTED -> Unit
            }
            result.focused
        }
    }

    override suspend fun focusBubbleWindow() {
        val current = bubbleWindowInfo.value
        if (!current.show || !current.requestFocus) return
        val showDock = showDockIcon(getCurrentMainWindowInfo().show)
        withContext(ioDispatcher) {
            val latest = bubbleWindowInfo.value
            if (!latest.show || !latest.requestFocus) return@withContext
            MacAppUtils.bringToFront(bubbleWindowTitle, showDock)
        }
    }

    override suspend fun hideSearchWindowAndRestoreFocus() {
        withCurrentSearchWindowFocusCancelled(dismissIfTargetUnavailable = true) { cancelledGeneration, target ->
            if (claimExplicitSearchDismissalIfOwned(cancelledGeneration)) {
                withContext(ioDispatcher) {
                    MacAppUtils.restoreSearchFocusTarget(
                        targetToken = target.token,
                        generation = cancelledGeneration,
                        timeoutMillis = SEARCH_FOCUS_RESTORE_TIMEOUT_MILLIS,
                    )
                }
            }
        }
    }

    /** Lock-only snapshot; capture readiness is still awaited off AWT by the existing action. */
    internal fun currentSearchPasteSession(): MacSearchPasteSession? =
        synchronized(searchWindowFocusStateLock) {
            val generation = searchWindowFocusOwnership.current()
            val info = getCurrentSearchWindowInfo()
            val captureId = capturedSearchFocusTarget.captureIdForGeneration(generation)
            if (
                generation <= 0L ||
                captureId == null ||
                !info.show ||
                info.trigger == WindowTrigger.PREVIEW ||
                !MacWindowFocusGenerationSource.isLatestRequest(generation) ||
                MacWindowFocusGenerationSource.current() != generation ||
                searchWindowFocusCoordinator.currentGeneration() != generation ||
                !searchWindowFocusOwnership.isOwned(generation, passivelyRetired = false)
            ) {
                null
            } else {
                MacSearchPasteSession(generation, info.presentationId, captureId)
            }
        }

    internal fun beginSearchPasteDecision(
        requestId: Long,
        session: MacSearchPasteSession,
    ): Boolean =
        synchronized(searchWindowFocusStateLock) {
            if (currentSearchPasteSession() != session || ownedSearchDecision != null) {
                false
            } else {
                ownedSearchDecision = requestId to session
                true
            }
        }

    internal fun endSearchPasteDecision(
        requestId: Long,
        session: MacSearchPasteSession,
    ) {
        synchronized(searchWindowFocusStateLock) {
            if (ownedSearchDecision == (requestId to session)) ownedSearchDecision = null
        }
    }

    internal fun ownsSearchPasteDecision(
        requestId: Long,
        session: MacSearchPasteSession,
    ): Boolean =
        synchronized(searchWindowFocusStateLock) {
            ownedSearchDecision == (requestId to session) && currentSearchPasteSession() == session
        }

    override fun createSearchPasteAction(
        size: Int,
        preparePaste: suspend (Int, PasteboardCommit) -> Boolean,
    ): suspend () -> Unit =
        frozenMacSearchPasteAction(currentSearchPasteSession()) { expectedSession ->
            pasteFromSearchSession(size, preparePaste, expectedSession)
        }

    internal fun createSearchPasteActionWithInterop(
        pasteData: PasteData,
        preparePaste: suspend (Int, PasteboardCommit) -> Boolean,
        onInteropDelivered: suspend (PasteData) -> Unit = {},
    ): suspend () -> Unit = createSearchPasteActionWithInterop(listOf(pasteData), preparePaste, onInteropDelivered)

    internal fun createSearchPasteActionWithInterop(
        pasteDataProvider: () -> PasteData?,
        preparePaste: suspend (Int, PasteboardCommit) -> Boolean,
        onInteropDelivered: suspend (PasteData) -> Unit = {},
    ): suspend () -> Unit =
        frozenMacSearchPasteAction(currentSearchPasteSession()) { expectedSession ->
            pasteFromSearchSession(
                size = 1,
                preparePaste = preparePaste,
                expectedSession = expectedSession,
                interopPasteDataProviders = listOf(pasteDataProvider),
                onInteropDelivered = { _, data -> if (data != null) onInteropDelivered(data) },
            )
        }

    internal fun createSearchPasteActionWithInterop(
        pasteDataList: List<PasteData>,
        preparePaste: suspend (Int, PasteboardCommit) -> Boolean,
        onInteropDelivered: suspend (PasteData) -> Unit = {},
    ): suspend () -> Unit =
        frozenMacSearchPasteAction(currentSearchPasteSession()) { expectedSession ->
            pasteFromSearchSession(
                size = pasteDataList.size,
                preparePaste = preparePaste,
                expectedSession = expectedSession,
                interopPasteData = pasteDataList,
                onInteropDelivered = { index, _ -> onInteropDelivered(pasteDataList[index]) },
            )
        }

    override suspend fun hideSearchWindowAndPaste(
        size: Int,
        preparePaste: suspend (Int, PasteboardCommit) -> Boolean,
    ) {
        val expectedSession = currentSearchPasteSession() ?: return
        pasteFromSearchSession(size, preparePaste, expectedSession)
    }

    private suspend fun pasteFromSearchSession(
        size: Int,
        preparePaste: suspend (Int, PasteboardCommit) -> Boolean,
        expectedSession: MacSearchPasteSession,
        interopPayloads: List<NexusDroidInteropPayload?>? = null,
        interopPasteData: List<PasteData>? = null,
        interopPasteDataProviders: List<() -> PasteData?>? = null,
        onInteropDelivered: suspend (Int, PasteData?) -> Unit = { _, _ -> },
        waitBetweenInteropDeliveries: suspend () -> Unit = {
            delay(NEXUS_DROID_INTEROP_MULTI_DELIVERY_DELAY_MILLIS.milliseconds)
        },
    ) {
        withCurrentSearchWindowFocusCancelled(expectedSession = expectedSession) { cancelledGeneration, target ->
            logger.info { "unActive search window" }
            logger.info {
                "Search paste requested generation=$cancelledGeneration " +
                    "targetPid=${target.processIdentifier} targetApp=${target.bundleIdentifier} " +
                    "items=${size.coerceAtLeast(1)}"
            }
            val sequenceJob = currentCoroutineContext()[Job]
            val pasteboardCommit =
                PasteboardCommit { publication ->
                    publishPasteboardIfGenerationCurrent(
                        lock = searchClipboardPublicationLock,
                        generation = cancelledGeneration,
                        isSequenceActive = { sequenceJob?.isActive != false },
                        isGenerationCurrent = {
                            explicitSearchActionOwnership.isOwned(cancelledGeneration) &&
                                MacWindowFocusGenerationSource.current() == cancelledGeneration &&
                                MacWindowFocusGenerationSource.isLatestRequest(cancelledGeneration)
                        },
                        publication = publication,
                    )
                }
            if (MacAppUtils.isAndroidEmulatorIdentifier(target.bundleIdentifier)) {
                if (!claimExplicitSearchDismissalIfOwned(
                        cancelledGeneration,
                    )
                ) {
                    return@withCurrentSearchWindowFocusCancelled
                }
                runAndroidEmulatorSearchPasteSequence(
                    size = size,
                    isActionCurrent = { isExplicitSearchActionCurrent(cancelledGeneration) },
                    isTargetReadyForItem = { index ->
                        withContext(ioDispatcher) {
                            if (index == 0) {
                                MacFocusRestoreStatus.restored(
                                    MacAppUtils.restoreSearchFocusTarget(
                                        targetToken = target.token,
                                        generation = cancelledGeneration,
                                        timeoutMillis = SEARCH_FOCUS_RESTORE_TIMEOUT_MILLIS,
                                    ),
                                )
                            } else {
                                MacAppUtils.isSearchPasteTargetCurrent(
                                    targetToken = target.token,
                                    generation = cancelledGeneration,
                                    timeoutMillis = SEARCH_TARGET_VALIDATION_TIMEOUT_MILLIS,
                                )
                            }
                        }
                    },
                    resolveInteropItem = { index, bridgeFailed ->
                        withContext(ioDispatcher) {
                            var resolvedPasteData: PasteData? = null
                            val payload =
                                interopPayloads?.getOrNull(index)
                                    ?: interopPasteData?.getOrNull(index)?.let { pasteData ->
                                        resolvedPasteData = pasteData
                                        if (!bridgeFailed) {
                                            NexusDroidInterop.payloadFor(pasteData, userDataPathProvider)
                                        } else {
                                            null
                                        }
                                    }
                                    ?: interopPasteDataProviders?.getOrNull(index)?.invoke()?.let { pasteData ->
                                        resolvedPasteData = pasteData
                                        if (!bridgeFailed) {
                                            NexusDroidInterop.payloadFor(pasteData, userDataPathProvider)
                                        } else {
                                            null
                                        }
                                    }
                            ResolvedAndroidEmulatorInteropItem(
                                payload = payload,
                                pasteData = resolvedPasteData,
                            )
                        }
                    },
                    deliverInterop = { payload ->
                        withContext(ioDispatcher) {
                            NexusDroidInterop.deliver(target.processIdentifier, payload)
                        }
                    },
                    onInteropDelivered = onInteropDelivered,
                    preparePaste = preparePaste,
                    pasteboardCommit = pasteboardCommit,
                    injectFallbackPaste = { index ->
                        if (index == 0) {
                            runDirectedSearchPaste(
                                generation = cancelledGeneration,
                                overrideKeyCodes = ANDROID_EMULATOR_CTRL_V_KEY_CODES,
                            ) { request ->
                                MacAppUtils.searchToBackAndControlVPaste(
                                    targetToken = target.token,
                                    generation = cancelledGeneration,
                                    request = request,
                                    timeoutMillis = SEARCH_PASTE_COMPLETION_TIMEOUT_MILLIS,
                                )
                            }
                        } else {
                            runDirectedSearchPaste(
                                generation = cancelledGeneration,
                                overrideKeyCodes = ANDROID_EMULATOR_CTRL_V_KEY_CODES,
                            ) { request ->
                                MacAppUtils.simulateControlVPasteForGeneration(
                                    targetToken = target.token,
                                    generation = cancelledGeneration,
                                    request = request,
                                    timeoutMillis = SEARCH_PASTE_COMPLETION_TIMEOUT_MILLIS,
                                )
                            }
                        }
                    },
                    onFallbackPasteFailed = {
                        if (
                            isExplicitSearchActionCurrent(cancelledGeneration) &&
                            withContext(ioDispatcher) { !MacAppUtils.checkAccessibilityPermissions() }
                        ) {
                            onAccessibilityPasteBlocked()
                        }
                    },
                    waitBetweenInteropDeliveries = waitBetweenInteropDeliveries,
                )
                return@withCurrentSearchWindowFocusCancelled
            }
            runGenerationOwnedPasteSequence(
                size = size,
                generation = cancelledGeneration,
                isGenerationCurrent = {
                    explicitSearchActionOwnership.isOwned(cancelledGeneration) &&
                        MacWindowFocusGenerationSource.current() == cancelledGeneration &&
                        MacWindowFocusGenerationSource.isLatestRequest(cancelledGeneration)
                },
                preparePaste = preparePaste,
                isPasteTargetReady = { true },
                pasteboardCommit = pasteboardCommit,
                restoreWithoutPaste = {
                    if (!claimExplicitSearchDismissalIfOwned(cancelledGeneration)) {
                        return@runGenerationOwnedPasteSequence
                    }
                    withContext(ioDispatcher) {
                        MacAppUtils.restoreSearchFocusTarget(
                            targetToken = target.token,
                            generation = cancelledGeneration,
                            timeoutMillis = SEARCH_FOCUS_RESTORE_TIMEOUT_MILLIS,
                        )
                    }
                },
                injectPreparedPaste = { index ->
                    val pasted =
                        if (index == 0) {
                            val pair = macPasteUtils.getPasteMemory()
                            if (!claimExplicitSearchDismissalIfOwned(cancelledGeneration)) {
                                false
                            } else {
                                runDirectedSearchPaste(cancelledGeneration) { request ->
                                    MacAppUtils.searchToBackAndPaste(
                                        targetToken = target.token,
                                        array = pair.first,
                                        count = pair.second,
                                        generation = cancelledGeneration,
                                        request = request,
                                        timeoutMillis = SEARCH_PASTE_COMPLETION_TIMEOUT_MILLIS,
                                    )
                                }
                            }
                        } else {
                            runDirectedSearchPaste(cancelledGeneration) { request ->
                                macPasteUtils.simulatePasteCommandForGeneration(
                                    targetToken = target.token,
                                    generation = cancelledGeneration,
                                    request = request,
                                    timeoutMillis = SEARCH_PASTE_COMPLETION_TIMEOUT_MILLIS,
                                )
                            }
                        }
                    if (!pasted && isExplicitSearchActionCurrent(cancelledGeneration)) {
                        // A bounded native request can fail before it activates the exact target.
                        // The shelf has already been hidden for item zero, so make one guarded exact
                        // restore attempt while the target lease is still alive. A newer recall
                        // advances the native generation and makes this operation fail closed.
                        val hasAccessibility =
                            withContext(ioDispatcher) {
                                MacAppUtils.restoreSearchFocusTarget(
                                    targetToken = target.token,
                                    generation = cancelledGeneration,
                                    timeoutMillis = SEARCH_FOCUS_RESTORE_TIMEOUT_MILLIS,
                                )
                                MacAppUtils.checkAccessibilityPermissions()
                            }
                        if (!hasAccessibility) {
                            // WindowServer drops every posted keystroke without Accessibility. The
                            // native layer now reports that failure; prompt instead of claiming a
                            // silent "pasted" state while the target app stays empty.
                            onAccessibilityPasteBlocked()
                        }
                    }
                    pasted
                },
                waitBetweenPastes = { delay(1000.milliseconds) },
                canPrepareNextPaste = {
                    withContext(ioDispatcher) {
                        MacAppUtils.isSearchPasteTargetCurrent(
                            targetToken = target.token,
                            generation = cancelledGeneration,
                            timeoutMillis = SEARCH_TARGET_VALIDATION_TIMEOUT_MILLIS,
                        )
                    }
                },
            )
        }
    }

    private suspend fun withCurrentSearchWindowFocusCancelled(
        dismissIfTargetUnavailable: Boolean = false,
        expectedSession: MacSearchPasteSession? = null,
        action: suspend (Long, MacCapturedFocusTarget) -> Unit,
    ) {
        val generation =
            synchronized(searchWindowFocusStateLock) {
                claimMacSearchPasteGeneration(
                    currentGeneration = searchWindowFocusOwnership.current(),
                    expectedGeneration = expectedSession?.generation,
                    identityMatches = expectedSession == null || currentSearchPasteSession() == expectedSession,
                    tryAcquire = explicitSearchActionOwnership::tryAcquire,
                )
            }
        if (generation <= 0L) return

        var focusSessionCancelled = false
        try {
            // Capture readiness is an action precondition, not a clipboard-preparation side effect.
            // Await off AWT before retiring the visible focus session. If the bounded wait expires,
            // leave the shelf/session/capture intact so Enter can be retried; importantly,
            // the user's clipboard and focus are unchanged. Escape must still dismiss a shelf
            // opened without any eligible external target (for example from our own settings).
            val target = awaitCapturedSearchFocusTarget(generation, expectedSession?.captureId)
            if (target == null && !dismissIfTargetUnavailable) {
                logger.warn { "Search focus target was not ready; explicit action left the shelf unchanged" }
                return
            }
            focusSessionCancelled =
                synchronized(searchWindowFocusStateLock) {
                    if (
                        !explicitSearchActionOwnership.isOwned(generation) ||
                        (expectedSession != null && currentSearchPasteSession() != expectedSession) ||
                        MacWindowFocusGenerationSource.current() != generation ||
                        !MacWindowFocusGenerationSource.isLatestRequest(generation) ||
                        !searchWindowFocusOwnership.isOwned(generation, passivelyRetired = false) ||
                        searchWindowFocusCoordinator.currentGeneration() != generation ||
                        !getCurrentSearchWindowInfo().show
                    ) {
                        false
                    } else {
                        searchWindowFocusCoordinator.cancelSession(generation)
                    }
                }
            if (!focusSessionCancelled) return

            // Retirement is an EDT-safe native tombstone. Do not wait for AppKit here: Kotlin
            // owns hiding A, while the generation-guarded target activation is queued on AppKit
            // main after any already-running A focus request. That queue order makes restore win
            // without ever putting Esc/selection behind a potentially unbounded main.sync.
            MacAppUtils.retireWindowFocusGeneration(generation)
            if (ownsDismissal(generation)) {
                if (target == null) {
                    claimExplicitSearchDismissalIfOwned(generation)
                } else {
                    action(generation, target)
                }
            }
        } finally {
            explicitSearchActionOwnership.release(generation)
            abortPendingSearchPasteRequest(generation)
            if (focusSessionCancelled) capturedSearchFocusTarget.releaseGeneration(generation)
        }
    }

    private fun isExplicitSearchActionCurrent(generation: Long): Boolean =
        generation > 0L &&
            explicitSearchActionOwnership.isOwned(generation) &&
            MacWindowFocusGenerationSource.current() == generation &&
            MacWindowFocusGenerationSource.isLatestRequest(generation)

    private fun ownsDismissal(generation: Long): Boolean =
        generation > 0L &&
            explicitSearchActionOwnership.isOwned(generation) &&
            MacWindowFocusGenerationSource.current() == generation &&
            MacWindowFocusGenerationSource.isLatestRequest(generation) &&
            searchWindowFocusOwnership.isOwned(generation, passivelyRetired = false) &&
            searchWindowFocusCoordinator.currentGeneration() == 0L &&
            getCurrentSearchWindowInfo().show

    private fun ownsPassiveLoss(generation: Long): Boolean =
        generation > 0L &&
            MacWindowFocusGenerationSource.current() == generation &&
            MacWindowFocusGenerationSource.isLatestRequest(generation) &&
            searchWindowFocusOwnership.isOwned(generation, passivelyRetired = true) &&
            searchWindowFocusCoordinator.currentGeneration() == 0L &&
            getCurrentSearchWindowInfo().show

    private suspend fun claimExplicitSearchDismissalIfOwned(generation: Long): Boolean =
        hideSearchWindowIfOwned(generation, passivelyRetired = false)

    private suspend fun hideSearchWindowIfOwned(
        generation: Long,
        passivelyRetired: Boolean,
    ): Boolean {
        // Consume ownership before AppKit can emit a focus-loss callback. Never hold a JVM
        // ownership lock or block AWT while waiting for the AppKit main queue.
        val presentationId =
            synchronized(searchWindowFocusStateLock) {
                var claimedPresentation = 0L
                val claimed =
                    searchWindowFocusOwnership.runIfOwned(
                        generation = generation,
                        passivelyRetired = passivelyRetired,
                        isCurrent = {
                            if (passivelyRetired) ownsPassiveLoss(generation) else ownsDismissal(generation)
                        },
                        action = { claimedPresentation = getCurrentSearchWindowInfo().presentationId },
                    )
                if (!claimed) return false
                claimedPresentation
            }
        return finishMacSearchDismissal(
            orderOut = { bubbleTitle, searchTitle ->
                MacAppUtils.orderOutSearchWindows(
                    generation,
                    bubbleTitle,
                    searchTitle,
                    NATIVE_WINDOW_FOCUS_REQUEST_TIMEOUT_MILLIS,
                )
            },
            hideIfCurrent = {
                synchronized(searchWindowFocusStateLock) {
                    if (!MacWindowFocusGenerationSource.isLatestRequest(generation)) return@synchronized false
                    hideSearchWindowIfPresentation(presentationId)
                    getCurrentSearchWindowInfo().presentationId == presentationId
                }
            },
        )
    }

    /**
     * Guarded macOS shelf paste verifies the captured frontmost process/window immediately before
     * posting Cmd+V on the HID event tap so Electron/Chromium, Qt/WeChat, and native inputs all
     * receive normal WindowServer key equivalents. Arm paste suppression for the duration of the
     * injection, and abort suppression if native posting cancels or fails before delivery.
     */
    private suspend fun runDirectedSearchPaste(
        generation: Long,
        overrideKeyCodes: List<Int>? = null,
        nativePaste: (Long) -> Int,
    ): Boolean {
        // A can be descheduled after its earlier sequence check while B commits. Revalidate and
        // publish under the same short lock used by B activation so stale A cannot replace B's
        // request or allocate a newer native request watermark.
        val pending =
            synchronized(searchWindowFocusStateLock) {
                if (
                    !explicitSearchActionOwnership.isOwned(generation) ||
                    MacWindowFocusGenerationSource.current() != generation ||
                    !MacWindowFocusGenerationSource.isLatestRequest(generation) ||
                    pendingSearchPasteRequest.get()?.generation?.let { it > generation } == true
                ) {
                    null
                } else {
                    val request = MacSearchPasteRequestSource.next()
                    val next = PendingSearchPasteRequest(generation, request)
                    pendingSearchPasteRequest.getAndSet(next)?.let { replaced ->
                        MacAppUtils.cancelSearchPasteRequest(replaced.request)
                    }
                    next
                }
            } ?: return false
        val request = pending.request
        val suppressionToken =
            lazyShortcutKeysListener.value.beginPasteSuppression(
                ShortcutKeysListener.PASTE_INJECTION_SUPPRESS_TIMEOUT,
                overrideKeyCodes = overrideKeyCodes,
            )
        var succeeded = false

        try {
            val startedAt = System.nanoTime()
            val status = awaitNativeSearchPaste(request, nativePaste)
            logger.info {
                "macOS directed paste generation=$generation request=$request " +
                    "status=${MacSearchPasteStatus.label(status)} " +
                    "elapsedMs=${(System.nanoTime() - startedAt) / 1_000_000}"
            }
            succeeded = MacSearchPasteStatus.succeeded(status)
            return succeeded
        } finally {
            if (!succeeded) {
                lazyShortcutKeysListener.value.abortPasteSuppression(suppressionToken)
            }
            MacAppUtils.cancelSearchPasteRequest(request)
            pendingSearchPasteRequest.compareAndSet(pending, null)
        }
    }

    private suspend fun awaitNativeSearchPaste(
        request: Long,
        nativePaste: (Long) -> Int,
    ): Int =
        suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation {
                MacAppUtils.cancelSearchPasteRequest(request)
            }
            ioScope.launch {
                val status =
                    runCatching { nativePaste(request) }
                        .onFailure { logger.warn(it) { "macOS native paste request=$request failed" } }
                        .getOrDefault(MacSearchPasteStatus.FAILED)
                if (continuation.isActive) runCatching { continuation.resume(status) }
            }
        }

    private fun abortPendingSearchPasteRequest(generation: Long) {
        while (true) {
            val pending = pendingSearchPasteRequest.get() ?: return
            if (pending.generation != generation) return
            if (pendingSearchPasteRequest.compareAndSet(pending, null)) {
                MacAppUtils.cancelSearchPasteRequest(pending.request)
                return
            }
        }
    }

    private fun abortPendingSearchPasteRequestBefore(generation: Long) {
        while (true) {
            val pending = pendingSearchPasteRequest.get() ?: return
            if (pending.generation >= generation) return
            if (pendingSearchPasteRequest.compareAndSet(pending, null)) {
                MacAppUtils.cancelSearchPasteRequest(pending.request)
                return
            }
        }
    }

    private suspend fun awaitNativeFocusDrain(): Boolean =
        withTimeoutOrNull(NATIVE_FOCUS_DRAIN_TIMEOUT_MILLIS) {
            suspendCancellableCoroutine { continuation ->
                ioScope.launch {
                    val drained =
                        MacAppUtils.drainWindowFocusMainQueue(
                            NATIVE_FOCUS_DRAIN_TIMEOUT_MILLIS.toInt(),
                        )
                    if (continuation.isActive) runCatching { continuation.resume(drained) }
                }
            }
        } == true

    /** The action path may briefly await capture; interactive recall itself never does. */
    private suspend fun awaitCapturedSearchFocusTarget(
        generation: Long,
        expectedCaptureId: Long? = null,
    ): MacCapturedFocusTarget? =
        withContext(ioDispatcher) {
            capturedSearchFocusTarget.awaitAndBind(
                generation = generation,
                timeoutMillis = SEARCH_TARGET_ACTION_WAIT_MILLIS,
                expectedCaptureId = expectedCaptureId,
            )
        }

    override suspend fun toPaste() {
        val hasAccessibility =
            withContext(ioDispatcher) { MacAppUtils.checkAccessibilityPermissions() }
        if (!hasAccessibility) {
            onAccessibilityPasteBlocked()
            return
        }
        lazyShortcutKeysListener.value.beginPasteSuppression(
            ShortcutKeysListener.PASTE_INJECTION_SUPPRESS_TIMEOUT,
        )
        withContext(ioDispatcher) {
            macPasteUtils.simulatePasteCommand()
        }
    }

    private fun getReadySearchWindow(generation: Long): MacNativeWindowTarget? =
        runCatching {
            if (
                searchWindowFocusCoordinator.currentGeneration() != generation ||
                !getCurrentSearchWindowInfo().show
            ) {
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
                MacNativeWindowTarget(
                    ownerWindow = window,
                    pointer = Pointer(handle),
                    showDockIcon = showDockIcon(getCurrentMainWindowInfo().show),
                )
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
                "generation=${result.generation}, completion=${result.completion}, " +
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
        const val NATIVE_FOCUS_DRAIN_TIMEOUT_MILLIS: Long = 250L
        const val NATIVE_WINDOW_FOCUS_REQUEST_TIMEOUT_MILLIS: Int = 200
        const val SEARCH_PASTE_COMPLETION_TIMEOUT_MILLIS: Int = 750
        const val SEARCH_FOCUS_RESTORE_TIMEOUT_MILLIS: Int = 500
        const val SEARCH_TARGET_VALIDATION_TIMEOUT_MILLIS: Int = 250
        const val SEARCH_TARGET_ACTION_WAIT_MILLIS: Long = 250L
        const val ACCESSIBILITY_PROMPT_COOLDOWN_MILLIS: Long = MacAccessibilityPromptCooldown.DEFAULT_COOLDOWN_MILLIS

        /**
         * Virtual key codes posted into an Android Emulator (QEMU) window: Control (59) then V (9).
         * The emulator is pasted with Ctrl+V, so suppression must match this exact sequence instead
         * of the user's configured macOS Cmd+V paste shortcut.
         */
        val ANDROID_EMULATOR_CTRL_V_KEY_CODES: List<Int> =
            listOf(NativeKeyEvent.VC_CONTROL, NativeKeyEvent.VC_V)
    }

    /**
     * macOS silently drops every posted keystroke when Accessibility is not granted, so the native
     * paste reports failure instead of claiming success. Surface a prompt at most once per
     * [ACCESSIBILITY_PROMPT_COOLDOWN_MILLIS] instead of failing quietly or spamming TCC alerts.
     */
    private suspend fun onAccessibilityPasteBlocked() {
        logger.warn { "macOS paste blocked: Accessibility permission is not granted" }
        if (accessibilityPromptCooldown.tryAcquirePrompt()) {
            withContext(ioDispatcher) { runCatching { MacAppUtils.requestAccessibilityPermissions() } }
        }
    }
}

/**
 * Rate-limits macOS Accessibility permission prompts so repeated paste attempts while Accessibility
 * is revoked still log warnings without spamming TCC alerts or stealing focus.
 */
internal class MacAccessibilityPromptCooldown(
    private val cooldownMillis: Long = DEFAULT_COOLDOWN_MILLIS,
    private val clockMillis: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    private val lastPromptAtMillis = AtomicLong(Long.MIN_VALUE)

    fun tryAcquirePrompt(): Boolean {
        while (true) {
            val now = clockMillis()
            val previous = lastPromptAtMillis.get()
            if (previous != Long.MIN_VALUE && now - previous < cooldownMillis) {
                return false
            }
            if (lastPromptAtMillis.compareAndSet(previous, now)) {
                return true
            }
        }
    }

    companion object {
        const val DEFAULT_COOLDOWN_MILLIS: Long = 30_000L
    }
}

private data class PendingSearchPasteRequest(
    val generation: Long,
    val request: Long,
)

/** Grants at most one explicit dismiss/paste transaction for a visible recall generation. */
internal class MacExplicitSearchActionOwnership {
    private val generation = AtomicLong(0L)

    fun tryAcquire(candidate: Long): Boolean = candidate > 0L && generation.compareAndSet(0L, candidate)

    fun isOwned(candidate: Long): Boolean = candidate > 0L && generation.get() == candidate

    fun release(candidate: Long): Boolean = candidate > 0L && generation.compareAndSet(candidate, 0L)

    fun cancelBefore(newGeneration: Long): Boolean {
        while (true) {
            val current = generation.get()
            if (current <= 0L || current >= newGeneration) return false
            if (generation.compareAndSet(current, 0L)) return true
        }
    }
}

// Once ownership is consumed, cancellation must not leave a visible shelf with no focus session.
internal suspend fun DesktopAppWindowManager.finishMacSearchDismissal(
    orderOut: (String, String) -> Unit,
    hideIfCurrent: () -> Boolean,
): Boolean =
    withContext(NonCancellable) {
        withContext(ioDispatcher) { orderOut(bubbleWindowTitle, searchWindowTitle) }
        hideIfCurrent()
    }

/**
 * Passive dismissal may wait briefly for an in-flight native focus request, but it must never
 * leave the shelf interaction suspended behind a wedged AppKit main queue. The visibility guard
 * remains authoritative even when the bounded barrier times out.
 */
internal suspend fun completeRetiredNativeFocusGenerationBounded(
    generation: Long,
    drainNativeFocus: suspend () -> Boolean,
    isActionCurrent: () -> Boolean,
    action: suspend () -> Unit,
): Boolean {
    if (generation > 0L) drainNativeFocus()
    if (!isActionCurrent()) return false
    action()
    return true
}

internal const val NEXUS_DROID_INTEROP_MULTI_DELIVERY_DELAY_MILLIS: Long = 200L

internal data class ResolvedAndroidEmulatorInteropItem(
    val payload: NexusDroidInteropPayload?,
    val pasteData: PasteData?,
)

/**
 * Delivers one or more search-shelf items to an Android Emulator target, preferring bilateral
 * [NexusDroidInterop] delivery and throttling between multi-select `DELIVERED` items so rapid back-
 * to-back clipboard deliveries do not overwrite each other on the guest side. Single-item delivery
 * (`size == 1`) incurs zero throttle delay.
 */
internal suspend fun runAndroidEmulatorSearchPasteSequence(
    size: Int,
    isActionCurrent: () -> Boolean,
    isTargetReadyForItem: suspend (index: Int) -> Boolean,
    resolveInteropItem: suspend (index: Int, bridgeFailed: Boolean) -> ResolvedAndroidEmulatorInteropItem,
    deliverInterop: suspend (NexusDroidInteropPayload) -> NexusDroidInteropResult,
    onInteropDelivered: suspend (index: Int, PasteData?) -> Unit,
    preparePaste: suspend (Int, PasteboardCommit) -> Boolean,
    pasteboardCommit: PasteboardCommit,
    injectFallbackPaste: suspend (index: Int) -> Boolean,
    onFallbackPasteFailed: suspend () -> Unit,
    waitBetweenInteropDeliveries: suspend () -> Unit = {
        delay(NEXUS_DROID_INTEROP_MULTI_DELIVERY_DELAY_MILLIS.milliseconds)
    },
    waitBetweenFallbackPastes: suspend () -> Unit = {
        delay(1000.milliseconds)
    },
    isTargetCurrentAfterFallbackDelay: suspend () -> Boolean = { isTargetReadyForItem(1) },
) {
    var bridgeFailed = false
    for (index in 0 until size) {
        if (!isActionCurrent()) break
        val targetReady = isTargetReadyForItem(index)
        if (!targetReady || !isActionCurrent()) break

        val resolvedItem = resolveInteropItem(index, bridgeFailed)
        val payload = resolvedItem.payload
        if (!bridgeFailed && payload != null) {
            val result = deliverInterop(payload)
            if (result == NexusDroidInteropResult.DELIVERED && isActionCurrent()) {
                onInteropDelivered(index, resolvedItem.pasteData)
                if (size > 1 && index < size - 1) {
                    waitBetweenInteropDeliveries()
                    if (!isActionCurrent()) break
                }
                continue
            }
            bridgeFailed = true
        }

        if (index > 0) waitBetweenFallbackPastes()
        if (index > 0 && !isTargetCurrentAfterFallbackDelay()) {
            break
        }
        if (!preparePaste(index, pasteboardCommit) || !isActionCurrent()) {
            break
        }
        val pasted = injectFallbackPaste(index)
        if (!pasted) {
            onFallbackPasteFailed()
            break
        }
    }
}

/**
 * Serializes clipboard preparation with generation-owned native injection delivery. Item N+1 is
 * never prepared until item N's CGEvent sequence has been posted, observed by the listener, and
 * followed by the product's bounded stabilization interval. This is deliberately not described as
 * target-consumption proof: macOS exposes no general acknowledgement that every target consumed a
 * rich clipboard payload.
 */
internal suspend fun runGenerationOwnedPasteSequence(
    size: Int,
    generation: Long,
    isGenerationCurrent: () -> Boolean,
    isPasteTargetReady: () -> Boolean,
    preparePaste: suspend (Int, PasteboardCommit) -> Boolean,
    pasteboardCommit: PasteboardCommit,
    restoreWithoutPaste: suspend () -> Unit,
    injectPreparedPaste: suspend (Int) -> Boolean,
    waitBetweenPastes: suspend () -> Unit,
    canPrepareNextPaste: suspend () -> Boolean = { true },
): Int {
    if (generation <= 0L || !isGenerationCurrent()) return 0
    // Target capture is deliberately awaited before entering this sequence. Never let clipboard
    // preparation/publication become the fallback readiness probe: a cold IO worker may miss the
    // bounded capture wait, and publishing first would destroy the user's clipboard even though no
    // process-directed paste can be delivered. The caller's restore callback atomically hides the
    // still-owned shelf; outer lifecycle cleanup releases the pending capture/action ownership.
    if (!isPasteTargetReady()) {
        restoreWithoutPaste()
        return 0
    }
    val firstPasteReady = preparePaste(0, pasteboardCommit)
    if (!isGenerationCurrent()) return 0
    if (!firstPasteReady) {
        restoreWithoutPaste()
        return 0
    }
    if (!injectPreparedPaste(0)) return 0

    var pastedCount = 1
    for (index in 1 until size) {
        waitBetweenPastes()
        if (!isGenerationCurrent() || !canPrepareNextPaste()) break
        val nextPasteReady = preparePaste(index, pasteboardCommit)
        if (!isGenerationCurrent()) break
        if (nextPasteReady) {
            if (!injectPreparedPaste(index)) break
            pastedCount += 1
        }
    }
    return pastedCount
}

/**
 * Serializes the generation watermark with the actual system clipboard write without ever making
 * AWT wait for that write. Callers suspend while the lock is held by a large rich/file payload;
 * the blocking section itself is executed exclusively on [dispatcher].
 */
internal suspend fun <T> withClipboardPublicationLinearized(
    lock: Any,
    dispatcher: CoroutineDispatcher,
    action: () -> T,
): T = withContext(dispatcher) { synchronized(lock, action) }

/**
 * The only critical section around clipboard publication. Slow payload production completes before
 * this function is called, so a newer recall never waits for HTML/RTF/file I/O. Either publication
 * wins first and B commits immediately after it, or B commits first and A publishes nothing.
 */
internal fun publishPasteboardIfGenerationCurrent(
    lock: Any,
    generation: Long,
    isSequenceActive: () -> Boolean,
    isGenerationCurrent: () -> Boolean,
    publication: () -> Unit,
): Boolean =
    synchronized(lock) {
        if (generation <= 0L || !isSequenceActive() || !isGenerationCurrent()) {
            false
        } else {
            publication()
            true
        }
    }

/**
 * Serializes publication and consumption of the generation that owns the visible search shelf.
 * [runIfOwned] claims the presentation atomically relative to [activate]. After AppKit
 * ordering, the caller rechecks the generation and presentation before publishing the hide.
 */
internal class MacSearchWindowFocusOwnership {
    private var visibleGeneration: Long = 0L
    private var passivelyRetired: Boolean = false

    @Synchronized
    fun activate(generation: Long) {
        require(generation > 0L)
        visibleGeneration = generation
        passivelyRetired = false
    }

    @Synchronized
    fun current(): Long = visibleGeneration

    @Synchronized
    fun clear(generation: Long): Boolean {
        if (generation <= 0L || visibleGeneration != generation) return false
        visibleGeneration = 0L
        passivelyRetired = false
        return true
    }

    @Synchronized
    fun clearCurrent() {
        visibleGeneration = 0L
        passivelyRetired = false
    }

    @Synchronized
    fun retirePassively(generation: Long): Boolean {
        if (generation <= 0L || visibleGeneration != generation) return false
        passivelyRetired = true
        return true
    }

    @Synchronized
    fun isOwned(
        generation: Long,
        passivelyRetired: Boolean,
    ): Boolean =
        generation > 0L &&
            visibleGeneration == generation &&
            this.passivelyRetired == passivelyRetired

    @Synchronized
    fun runIfOwned(
        generation: Long,
        passivelyRetired: Boolean,
        isCurrent: () -> Boolean,
        action: () -> Unit,
    ): Boolean {
        if (!isOwned(generation, passivelyRetired) || !isCurrent()) return false
        visibleGeneration = 0L
        this.passivelyRetired = false
        action()
        return true
    }
}

private data class MacNativeWindowTarget(
    // Retain the AWT owner while the detached native request is in flight, but never access it
    // outside the EDT snapshot in getReadySearchWindow.
    val ownerWindow: ComposeWindow,
    val pointer: Pointer,
    val showDockIcon: Boolean,
)

/**
 * Owns one native focus-target lease. Replacement, generation binding and terminal release are
 * serialized here so every native token is released exactly once even when passive loss, explicit
 * paste and a newer recall race on different dispatchers.
 */
internal class MacCapturedFocusTargetStore(
    private val bindNative: (Long, Long) -> Boolean,
    private val releaseNative: (Long) -> Boolean,
) {
    private var nextCaptureId: Long = 0L
    private var pendingCapture: Capture? = null
    private var lease: Lease? = null

    fun beginCapture(): Capture {
        val replaced: Lease?
        val cancelled: Capture?
        val capture: Capture
        synchronized(this) {
            check(nextCaptureId < Long.MAX_VALUE)
            nextCaptureId += 1L
            capture = Capture(nextCaptureId)
            replaced = lease
            cancelled = pendingCapture
            lease = null
            pendingCapture = capture
            cancelled?.terminal = true
        }
        cancelled?.completion?.complete(null)
        replaced?.target?.token?.let(releaseNative)
        return capture
    }

    fun completeCapture(
        capture: Capture,
        target: MacCapturedFocusTarget?,
        onAccepted: (MacCapturedFocusTarget) -> Unit = {},
    ): Boolean {
        var accepted = false
        synchronized(this) {
            if (pendingCapture === capture && !capture.terminal) {
                pendingCapture = null
                if (target == null) {
                    capture.terminal = true
                    capture.completion.complete(null)
                    accepted = true
                } else {
                    val generation = capture.generation
                    if (generation <= 0L || bindNative(target.token, generation)) {
                        lease =
                            Lease(
                                target = target,
                                generation = generation,
                                captureId = capture.id,
                            )
                        capture.terminal = true
                        onAccepted(target)
                        capture.completion.complete(target)
                        accepted = true
                    } else {
                        capture.terminal = true
                        capture.completion.complete(null)
                    }
                }
            }
        }
        if (!accepted && target != null) releaseNative(target.token)
        return accepted
    }

    fun replace(target: MacCapturedFocusTarget) {
        completeCapture(beginCapture(), target)
    }

    fun bind(
        generation: Long,
        expectedCaptureId: Long? = null,
    ): MacCapturedFocusTarget? {
        if (generation <= 0L) return null
        var rejected: MacCapturedFocusTarget? = null
        val bound =
            synchronized(this) {
                val currentCaptureId = pendingCapture?.id ?: lease?.captureId ?: 0L
                if (expectedCaptureId != null && currentCaptureId != expectedCaptureId) {
                    return@synchronized null
                }
                pendingCapture?.let { capture ->
                    if (!capture.terminal && generation >= capture.generation) {
                        capture.generation = generation
                    }
                }
                val current = lease ?: return@synchronized null
                when {
                    current.generation == generation -> current.target
                    current.generation > generation -> null
                    bindNative(current.target.token, generation) -> {
                        lease = current.copy(generation = generation)
                        current.target
                    }
                    else -> {
                        lease = null
                        rejected = current.target
                        null
                    }
                }
            }
        rejected?.token?.let(releaseNative)
        return bound
    }

    suspend fun awaitAndBind(
        generation: Long,
        timeoutMillis: Long,
        expectedCaptureId: Long? = null,
    ): MacCapturedFocusTarget? {
        bind(generation, expectedCaptureId)?.let { return it }
        val completion =
            synchronized(this) {
                pendingCapture
                    ?.takeIf {
                        !it.terminal &&
                            it.generation == generation &&
                            (expectedCaptureId == null || it.id == expectedCaptureId)
                    }?.completion
            } ?: return target(generation, expectedCaptureId)
        withTimeoutOrNull(timeoutMillis) { completion.await() }
        return bind(generation, expectedCaptureId)
    }

    @Synchronized
    fun target(
        generation: Long,
        expectedCaptureId: Long? = null,
    ): MacCapturedFocusTarget? =
        lease
            ?.takeIf {
                it.generation == generation &&
                    (expectedCaptureId == null || it.captureId == expectedCaptureId)
            }?.target

    @Synchronized
    fun currentCaptureId(): Long = pendingCapture?.id ?: lease?.captureId ?: 0L

    @Synchronized
    fun captureIdForGeneration(generation: Long): Long? =
        pendingCapture?.takeIf { !it.terminal && it.generation == generation }?.id
            ?: lease?.takeIf { it.generation == generation }?.captureId

    fun releaseCapture(captureId: Long): Boolean {
        if (captureId <= 0L) return false
        val released: Lease?
        val cancelled: Capture?
        synchronized(this) {
            released = lease?.takeIf { it.captureId == captureId }
            if (released != null) lease = null
            cancelled = pendingCapture?.takeIf { it.id == captureId }
            if (cancelled != null) {
                cancelled.terminal = true
                pendingCapture = null
            }
        }
        cancelled?.completion?.complete(null)
        return released?.let { releaseNative(it.target.token) } ?: (cancelled != null)
    }

    fun releaseGeneration(generation: Long): Boolean {
        if (generation <= 0L) return false
        val released: Lease?
        val cancelled: Capture?
        synchronized(this) {
            released = lease?.takeIf { it.generation == generation }
            if (released != null) lease = null
            cancelled = pendingCapture?.takeIf { it.generation == generation }
            if (cancelled != null) {
                cancelled.terminal = true
                pendingCapture = null
            }
        }
        cancelled?.completion?.complete(null)
        return released?.let { releaseNative(it.target.token) } ?: (cancelled != null)
    }

    fun releaseAll(): Boolean {
        val released: Lease?
        val cancelled: Capture?
        synchronized(this) {
            released = lease
            cancelled = pendingCapture
            lease = null
            pendingCapture = null
            cancelled?.terminal = true
        }
        cancelled?.completion?.complete(null)
        val nativeReleased = released?.let { releaseNative(it.target.token) } ?: false
        return nativeReleased || cancelled != null
    }

    @Synchronized
    internal fun generation(): Long = lease?.generation ?: 0L

    internal class Capture internal constructor(
        val id: Long,
    ) {
        internal val completion = CompletableDeferred<MacCapturedFocusTarget?>()
        internal var generation: Long = 0L
        internal var terminal: Boolean = false
    }

    private data class Lease(
        val target: MacCapturedFocusTarget,
        val generation: Long = 0L,
        val captureId: Long,
    )
}

private data class MacAppInfo(
    val bundleIdentifier: String,
    val localizedName: String,
    val processIdentifier: Long = 0L,
) {

    override fun toString(): String = "MacAppInfo(bundleIdentifier='$bundleIdentifier', localizedName='$localizedName')"
}
