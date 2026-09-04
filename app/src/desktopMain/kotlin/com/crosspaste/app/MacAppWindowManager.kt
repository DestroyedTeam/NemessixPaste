package com.crosspaste.app

import androidx.compose.ui.awt.ComposeWindow
import com.crosspaste.config.DesktopConfigManager
import com.crosspaste.listener.PasteSuppressionToken
import com.crosspaste.listener.ShortcutKeys
import com.crosspaste.listener.ShortcutKeysListener
import com.crosspaste.paste.PasteboardCommit
import com.crosspaste.path.UserDataPathProvider
import com.crosspaste.platform.macos.MacAppUtils
import com.crosspaste.platform.macos.MacPasteUtils
import com.crosspaste.platform.macos.MacSearchPasteRequestSource
import com.crosspaste.platform.macos.MacSearchPasteStatus
import com.crosspaste.utils.getSystemProperty
import com.crosspaste.utils.ioDispatcher
import com.crosspaste.utils.mainDispatcher
import com.sun.jna.Pointer
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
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

class MacAppWindowManager(
    private val appInfo: AppInfo,
    appSize: DesktopAppSize,
    private val lazyConfigManager: Lazy<DesktopConfigManager>,
    lazyShortcutKeys: Lazy<ShortcutKeys>,
    private val lazyShortcutKeysListener: Lazy<ShortcutKeysListener>,
    private val userDataPathProvider: UserDataPathProvider,
) : DesktopAppWindowManager(appSize) {

    private val searchWindowFocusCoordinator = MacWindowFocusCoordinator()
    private val searchWindowFocusOwnership = MacSearchWindowFocusOwnership()
    private val explicitSearchActionOwnership = MacExplicitSearchActionOwnership()
    private val searchWindowFocusStateLock = Any()
    private val searchClipboardPublicationLock = Any()
    private val pendingSearchPasteSuppression = AtomicReference<PendingSearchPasteSuppression?>()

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

    internal suspend fun activateSearchWindowFocusSession(generation: Long): Boolean {
        if (generation <= 0L) return false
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
                    explicitSearchActionOwnership.cancelBefore(generation)
                    abortPendingSearchPasteSuppressionBefore(generation)
                    true
                }
            }
        if (!requestAccepted) {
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
                abortPendingSearchPasteSuppression(generation)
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
                abortPendingSearchPasteSuppression(generation)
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
        MacAppUtils.bringToFront(bubbleWindowTitle, showDockIcon(getCurrentMainWindowInfo().show))
    }

    override suspend fun hideSearchWindowAndRestoreFocus() {
        withCurrentSearchWindowFocusCancelled { cancelledGeneration ->
            val prevAppId = prevMacAppInfo.value?.bundleIdentifier ?: ""
            if (claimExplicitSearchDismissalIfOwned(cancelledGeneration)) {
                withContext(ioDispatcher) {
                    MacAppUtils.searchToBack(prevAppId, cancelledGeneration)
                }
            }
        }
    }

    override suspend fun hideSearchWindowAndPaste(
        size: Int,
        preparePaste: suspend (Int, PasteboardCommit) -> Boolean,
    ) {
        withCurrentSearchWindowFocusCancelled { cancelledGeneration ->
            logger.info { "unActive search window" }
            val prevAppId = prevMacAppInfo.value?.bundleIdentifier ?: ""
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
            runGenerationOwnedPasteSequence(
                size = size,
                generation = cancelledGeneration,
                isGenerationCurrent = {
                    explicitSearchActionOwnership.isOwned(cancelledGeneration) &&
                        MacWindowFocusGenerationSource.current() == cancelledGeneration &&
                        MacWindowFocusGenerationSource.isLatestRequest(cancelledGeneration)
                },
                preparePaste = preparePaste,
                pasteboardCommit = pasteboardCommit,
                restoreWithoutPaste = {
                    if (!claimExplicitSearchDismissalIfOwned(cancelledGeneration)) {
                        return@runGenerationOwnedPasteSequence
                    }
                    withContext(ioDispatcher) {
                        MacAppUtils.searchToBack(prevAppId, cancelledGeneration)
                    }
                },
                injectPreparedPaste = { index ->
                    if (index == 0) {
                        val pair = macPasteUtils.getPasteMemory()
                        if (!claimExplicitSearchDismissalIfOwned(cancelledGeneration)) {
                            false
                        } else {
                            runSearchPasteWithSuppression(cancelledGeneration) { request ->
                                MacAppUtils.searchToBackAndPaste(
                                    appName = prevAppId,
                                    array = pair.first,
                                    count = pair.second,
                                    generation = cancelledGeneration,
                                    request = request,
                                    timeoutMillis = SEARCH_PASTE_COMPLETION_TIMEOUT_MILLIS,
                                )
                            }
                        }
                    } else {
                        runSearchPasteWithSuppression(cancelledGeneration) { request ->
                            macPasteUtils.simulatePasteCommandForGeneration(cancelledGeneration, request)
                        }
                    }
                },
                waitBetweenPastes = { delay(1000.milliseconds) },
                canPrepareNextPaste = {
                    withContext(ioDispatcher) {
                        MacAppUtils.isSearchPasteTargetCurrent(cancelledGeneration)
                    }
                },
            )
        }
    }

    private suspend fun withCurrentSearchWindowFocusCancelled(action: suspend (Long) -> Unit) {
        val generation =
            synchronized(searchWindowFocusStateLock) {
                val current = searchWindowFocusOwnership.current()
                if (current <= 0L || !explicitSearchActionOwnership.tryAcquire(current)) {
                    0L
                } else {
                    searchWindowFocusCoordinator.cancelSession(current)
                    current
                }
            }
        if (generation <= 0L) return

        try {
            // Retirement is an EDT-safe native tombstone. Do not wait for AppKit here: Kotlin
            // owns hiding A, while the generation-guarded target activation is queued on AppKit
            // main after any already-running A focus request. That queue order makes restore win
            // without ever putting Esc/selection behind a potentially unbounded main.sync.
            MacAppUtils.retireWindowFocusGeneration(generation)
            if (ownsDismissal(generation)) action(generation)
        } finally {
            explicitSearchActionOwnership.release(generation)
            abortPendingSearchPasteSuppression(generation)
        }
    }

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

    /**
     * The ownership check and hide are serialized with session activation, so A cannot pass its
     * check and then hide the state after generation B has committed on another UI callback.
     */
    private fun hideSearchWindowIfOwned(
        generation: Long,
        passivelyRetired: Boolean,
    ): Boolean =
        synchronized(searchWindowFocusStateLock) {
            searchWindowFocusOwnership.runIfOwned(
                generation = generation,
                passivelyRetired = passivelyRetired,
                isCurrent = {
                    MacWindowFocusGenerationSource.current() == generation &&
                        MacWindowFocusGenerationSource.isLatestRequest(generation) &&
                        searchWindowFocusCoordinator.currentGeneration() == 0L &&
                        getCurrentSearchWindowInfo().show
                },
                action = ::hideSearchWindow,
            )
        }

    /** Atomically claims and hides A; every blocking native completion runs later on IO. */
    private fun claimExplicitSearchDismissalIfOwned(generation: Long): Boolean =
        synchronized(searchWindowFocusStateLock) {
            searchWindowFocusOwnership.runIfOwned(
                generation = generation,
                passivelyRetired = false,
                isCurrent = {
                    explicitSearchActionOwnership.isOwned(generation) &&
                        MacWindowFocusGenerationSource.current() == generation &&
                        MacWindowFocusGenerationSource.isLatestRequest(generation) &&
                        searchWindowFocusCoordinator.currentGeneration() == 0L &&
                        getCurrentSearchWindowInfo().show
                },
                action = ::hideSearchWindow,
            )
        }

    private suspend fun runSearchPasteWithSuppression(
        generation: Long,
        nativePaste: (Long) -> Int,
    ): Boolean {
        val listener = lazyShortcutKeysListener.value
        // A can be descheduled after its earlier sequence check while B commits and installs a
        // request. Revalidate and publish under the same short lock used by B activation so stale A
        // can neither replace B's listener token nor allocate a newer native request watermark.
        val pending =
            synchronized(searchWindowFocusStateLock) {
                if (
                    !explicitSearchActionOwnership.isOwned(generation) ||
                    MacWindowFocusGenerationSource.current() != generation ||
                    !MacWindowFocusGenerationSource.isLatestRequest(generation) ||
                    pendingSearchPasteSuppression.get()?.generation?.let { it > generation } == true
                ) {
                    null
                } else {
                    val token =
                        listener.beginPasteSuppression(
                            ShortcutKeysListener.PASTE_INJECTION_SUPPRESS_TIMEOUT,
                        )
                    val request = MacSearchPasteRequestSource.next()
                    val next = PendingSearchPasteSuppression(generation, request, token)
                    pendingSearchPasteSuppression.getAndSet(next)?.let { replaced ->
                        MacAppUtils.cancelSearchPasteRequest(replaced.request)
                        listener.abortPasteSuppression(replaced.token)
                    }
                    next
                }
            } ?: return false
        val token = pending.token
        val request = pending.request

        var succeeded = false
        try {
            val status = awaitNativeSearchPaste(request, nativePaste)
            succeeded =
                MacSearchPasteStatus.succeeded(status) &&
                listener.awaitPasteSuppressionCompletion(
                    token,
                    ShortcutKeysListener.PASTE_INJECTION_EVENT_ACK_TIMEOUT,
                )
            return succeeded
        } finally {
            // This is a short native tombstone. It is safe in a cancellation callback and makes a
            // JNA call that has not started yet fail closed when its IO worker eventually runs.
            MacAppUtils.cancelSearchPasteRequest(request)
            pendingSearchPasteSuppression.compareAndSet(pending, null)
            if (!succeeded) listener.abortPasteSuppression(token)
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
                        .getOrDefault(MacSearchPasteStatus.FAILED)
                if (continuation.isActive) runCatching { continuation.resume(status) }
            }
        }

    private fun abortPendingSearchPasteSuppression(generation: Long) {
        while (true) {
            val pending = pendingSearchPasteSuppression.get() ?: return
            if (pending.generation != generation) return
            if (pendingSearchPasteSuppression.compareAndSet(pending, null)) {
                MacAppUtils.cancelSearchPasteRequest(pending.request)
                lazyShortcutKeysListener.value.abortPasteSuppression(pending.token)
                return
            }
        }
    }

    private fun abortPendingSearchPasteSuppressionBefore(generation: Long) {
        while (true) {
            val pending = pendingSearchPasteSuppression.get() ?: return
            if (pending.generation >= generation) return
            if (pendingSearchPasteSuppression.compareAndSet(pending, null)) {
                MacAppUtils.cancelSearchPasteRequest(pending.request)
                lazyShortcutKeysListener.value.abortPasteSuppression(pending.token)
                return
            }
        }
    }

    private suspend fun awaitNativeFocusDrain(): Boolean =
        withTimeoutOrNull(NATIVE_FOCUS_DRAIN_TIMEOUT_MILLIS) {
            suspendCancellableCoroutine { continuation ->
                ioScope.launch {
                    MacAppUtils.drainWindowFocusMainQueue()
                    if (continuation.isActive) runCatching { continuation.resume(Unit) }
                }
            }
        } != null

    override suspend fun toPaste() {
        lazyShortcutKeysListener.value.beginPasteSuppression(
            ShortcutKeysListener.PASTE_INJECTION_SUPPRESS_TIMEOUT,
        )
        macPasteUtils.simulatePasteCommand()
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
        const val SEARCH_PASTE_COMPLETION_TIMEOUT_MILLIS: Int = 750
    }
}

private data class PendingSearchPasteSuppression(
    val generation: Long,
    val request: Long,
    val token: PasteSuppressionToken,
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
    preparePaste: suspend (Int, PasteboardCommit) -> Boolean,
    pasteboardCommit: PasteboardCommit,
    restoreWithoutPaste: suspend () -> Unit,
    injectPreparedPaste: suspend (Int) -> Boolean,
    waitBetweenPastes: suspend () -> Unit,
    canPrepareNextPaste: suspend () -> Boolean = { true },
): Int {
    if (generation <= 0L || !isGenerationCurrent()) return 0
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
 * [runIfOwned] performs its final ownership check and hide action atomically relative to
 * [activate], preventing a stale A dismissal from hiding a newly committed B session.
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

private data class MacAppInfo(
    val bundleIdentifier: String,
    val localizedName: String,
) {

    override fun toString(): String = "MacAppInfo(bundleIdentifier='$bundleIdentifier', localizedName='$localizedName')"
}
