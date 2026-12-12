package com.destroyedteam.nemessixpaste.paste

import androidx.compose.foundation.ContextMenuItem
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import com.composables.icons.materialsymbols.MaterialSymbols
import com.composables.icons.materialsymbols.rounded.Check
import com.destroyedteam.nemessixpaste.app.AppControl
import com.destroyedteam.nemessixpaste.app.AppFileChooser
import com.destroyedteam.nemessixpaste.app.AppInfo
import com.destroyedteam.nemessixpaste.app.AppWindowManager
import com.destroyedteam.nemessixpaste.app.DesktopAppWindowManager
import com.destroyedteam.nemessixpaste.app.FileSelectionMode
import com.destroyedteam.nemessixpaste.app.WindowTrigger
import com.destroyedteam.nemessixpaste.core.nativecore.CompositeContentSummary
import com.destroyedteam.nemessixpaste.core.nativecore.NemessixCoreBridge
import com.destroyedteam.nemessixpaste.core.nativecore.PasteDeliveryMode
import com.destroyedteam.nemessixpaste.core.nativecore.PastePlanRequest
import com.destroyedteam.nemessixpaste.core.nativecore.TargetOs
import com.destroyedteam.nemessixpaste.db.paste.PasteDao
import com.destroyedteam.nemessixpaste.db.paste.PasteTagDao
import com.destroyedteam.nemessixpaste.db.sync.SyncState
import com.destroyedteam.nemessixpaste.i18n.GlobalCopywriter
import com.destroyedteam.nemessixpaste.image.OCRModule
import com.destroyedteam.nemessixpaste.notification.MessageType
import com.destroyedteam.nemessixpaste.notification.NotificationManager
import com.destroyedteam.nemessixpaste.paste.composite.CompositeClipboardService
import com.destroyedteam.nemessixpaste.paste.composite.CompositeCollectorService
import com.destroyedteam.nemessixpaste.paste.extract.ExtractedSubItem
import com.destroyedteam.nemessixpaste.paste.extract.SubItemExtractorService
import com.destroyedteam.nemessixpaste.paste.extract.SubItemKind
import com.destroyedteam.nemessixpaste.paste.extract.SubItemPayload
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createTextPasteItem
import com.destroyedteam.nemessixpaste.paste.item.ImagesPasteItem
import com.destroyedteam.nemessixpaste.paste.item.PasteFiles
import com.destroyedteam.nemessixpaste.paste.item.PasteItem
import com.destroyedteam.nemessixpaste.paste.item.getFilePaths
import com.destroyedteam.nemessixpaste.path.UserDataPathProvider
import com.destroyedteam.nemessixpaste.sync.SyncManager
import com.destroyedteam.nemessixpaste.task.TaskSubmitter
import com.destroyedteam.nemessixpaste.ui.base.UISupport
import com.destroyedteam.nemessixpaste.ui.contextmenu.ContextMenuDivider
import com.destroyedteam.nemessixpaste.ui.contextmenu.ContextMenuGroup
import com.destroyedteam.nemessixpaste.ui.contextmenu.MaterialContextMenuItem
import com.destroyedteam.nemessixpaste.ui.model.PasteSearchViewModel
import com.destroyedteam.nemessixpaste.ui.paste.PasteDataScope
import com.destroyedteam.nemessixpaste.ui.theme.AppUIColors
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.small
import com.destroyedteam.nemessixpaste.utils.getPlatformUtils
import com.destroyedteam.nemessixpaste.utils.ioDispatcher
import com.destroyedteam.nemessixpaste.utils.namedScope
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import okio.Path
import okio.Path.Companion.toOkioPath
import java.io.File
import java.nio.file.Files

class DesktopPasteMenuService(
    private val appControl: AppControl,
    private val appInfo: AppInfo,
    appWindowManager: AppWindowManager,
    private val copywriter: GlobalCopywriter,
    private val notificationManager: NotificationManager,
    private val pasteboardService: PasteboardService,
    private val pasteDao: PasteDao,
    private val pasteTagDao: PasteTagDao,
    private val pasteSearchViewModel: PasteSearchViewModel,
    private val ocrModule: OCRModule,
    private val syncManager: SyncManager,
    private val taskSubmitter: TaskSubmitter,
    private val uiSupport: UISupport,
    private val userDataPathProvider: UserDataPathProvider,
    private val menuScope: CoroutineScope = namedScope(ioDispatcher, "DesktopPasteMenuService"),
    private val macPasteDecisionController: MacShelfPasteDecisionController? = null,
    private val appFileChooser: AppFileChooser? = null,
    private val subItemExtractorService: SubItemExtractorService? = null,
    private val compositeClipboardService: CompositeClipboardService? = null,
    private val compositeCollectorService: CompositeCollectorService? = null,
    private val selectedPasteDataProvider: (() -> List<PasteData>)? = null,
) : PasteMenuService {

    companion object {
        private const val CUT_UNDO_DELAY_MS = 60_000L
    }

    private val desktopAppWindowManager = appWindowManager as DesktopAppWindowManager

    private val extractor: SubItemExtractorService by lazy {
        subItemExtractorService ?: SubItemExtractorService(userDataPathProvider)
    }

    private val compositeService: CompositeClipboardService by lazy {
        compositeClipboardService ?: CompositeClipboardService(userDataPathProvider, extractor)
    }

    private val logger = KotlinLogging.logger {}

    private val _pendingCutPasteId = MutableStateFlow<Long?>(null)
    val pendingCutPasteId: StateFlow<Long?> = _pendingCutPasteId.asStateFlow()
    private var pendingCutJob: Job? = null

    private fun copySingleFile(
        id: Long,
        pasteItem: PasteItem,
    ) {
        menuScope.launch {
            pasteboardService
                .tryWritePasteboard(
                    id = id,
                    pasteItem = pasteItem,
                    localOnly = true,
                ).onSuccess {
                    notificationManager.sendNotification(
                        title = { it.getText("copy_successful") },
                        messageType = MessageType.Success,
                    )
                }.onFailure {
                    notificationManager.sendNotification(
                        title = { it.getText("copy_failed") },
                        messageType = MessageType.Error,
                    )
                }
        }
    }

    override fun copyPasteData(pasteData: PasteData) {
        menuScope.launch {
            pasteboardService
                .tryWritePasteboard(
                    pasteData = pasteData,
                    localOnly = true,
                ).onSuccess {
                    notificationManager.sendNotification(
                        title = { it.getText("copy_successful") },
                        messageType = MessageType.Success,
                    )
                }.onFailure {
                    notificationManager.sendNotification(
                        title = { it.getText("copy_failed") },
                        messageType = MessageType.Error,
                    )
                }
        }
    }

    private fun cutPasteData(pasteData: PasteData) {
        menuScope.launch {
            pasteboardService
                .tryWritePasteboard(
                    pasteData = pasteData,
                    localOnly = true,
                ).onSuccess {
                    pendingCutJob?.cancel()
                    _pendingCutPasteId.value = null

                    pendingCutJob =
                        menuScope.launch {
                            pasteDao.cutPasteData(pasteData.id, CUT_UNDO_DELAY_MS)
                            _pendingCutPasteId.value = pasteData.id
                            delay(CUT_UNDO_DELAY_MS)
                            _pendingCutPasteId.value = null
                            pendingCutJob = null
                        }
                    notificationManager.sendNotification(
                        title = { it.getText("copy_successful") },
                        messageType = MessageType.Success,
                    )
                }.onFailure {
                    notificationManager.sendNotification(
                        title = { it.getText("copy_failed") },
                        messageType = MessageType.Error,
                    )
                }
        }
    }

    fun cancelCut() {
        menuScope.launch {
            pendingCutJob?.cancel()
            pendingCutJob = null
            _pendingCutPasteId.value?.let { id ->
                pasteDao.updatePasteState(id, PasteState.LOADED)
            }
            _pendingCutPasteId.value = null
        }
    }

    override fun openPasteData(
        pasteData: PasteData,
        index: Int,
    ) {
        menuScope.launch {
            uiSupport.openPasteData(pasteData, index)
            val pasteType = pasteData.getType()
            if (pasteType.isText() || pasteType.isHtml()) {
                if (!desktopAppWindowManager.getCurrentSearchWindowInfo().show) {
                    desktopAppWindowManager.showMainWindow(WindowTrigger.SYSTEM)
                }
            } else if (pasteType.isColor()) {
                desktopAppWindowManager.showMainWindow(WindowTrigger.SYSTEM)
            } else {
                desktopAppWindowManager.hideMainWindow()
            }
        }
    }

    override fun deletePasteData(pasteData: PasteData) {
        menuScope.launch {
            pasteDao.markDeletePasteData(pasteData.id)
        }
    }

    override fun quickPasteFromMainWindow(pasteData: PasteData) {
        val preparePaste: suspend (PasteboardCommit) -> Boolean = { commit ->
            pasteboardService
                .tryWritePasteboard(
                    pasteData = pasteData,
                    localOnly = true,
                    updateCreateTime = true,
                    commit = commit,
                ).getOrNull() != null
        }
        val action =
            (desktopAppWindowManager as? com.destroyedteam.nemessixpaste.app.MacAppWindowManager)
                ?.createMainPasteActionWithInterop(
                    pasteData,
                    preparePaste,
                    onInteropDelivered = { pasteboardService.updatePasteRecency(pasteData) },
                )
                ?: desktopAppWindowManager.createMainPasteAction(preparePaste)
        menuScope.launch { action() }
    }

    override fun quickPasteFromSearchWindow(pasteData: PasteData) {
        val sequentialSteps = resolveSequentialP6StepsIfNeeded(pasteData)
        if (sequentialSteps != null && sequentialSteps.size > 1) {
            val sequentialPasteData =
                sequentialSteps.map { stepItem ->
                    PasteData(
                        id = -1L,
                        appInstanceId = appInfo.appInstanceId,
                        pasteAppearItem = stepItem,
                        pasteCollection = PasteCollection(emptyList()),
                        pasteType = stepItem.getPasteType().type,
                        size = stepItem.size,
                        hash = stepItem.hash,
                        pasteState = PasteState.LOADED,
                    )
                }
            val action =
                (desktopAppWindowManager as? com.destroyedteam.nemessixpaste.app.MacAppWindowManager)
                    ?.createSearchPasteActionWithInterop(
                        pasteDataList = sequentialPasteData,
                        preparePaste = { index, commit ->
                            pasteboardService
                                .tryWritePasteboard(
                                    pasteData = sequentialPasteData[index],
                                    localOnly = true,
                                    primary = true,
                                    commit = commit,
                                ).getOrNull() != null
                        },
                        onInteropDelivered = { pasteboardService.updatePasteRecency(pasteData) },
                    )
                    ?: desktopAppWindowManager.createSearchPasteAction(sequentialSteps.size) { index, commit ->
                        val transient = sequentialPasteData[index]
                        pasteboardService
                            .tryWritePasteboard(
                                pasteData = transient,
                                localOnly = true,
                                primary = true,
                                commit = commit,
                            ).getOrNull() != null
                    }
            menuScope.launch { action() }
            return
        }

        val preparePaste: suspend (Int, PasteboardCommit) -> Boolean = { _, commit ->
            // Record the frozen item identity/type, never clipboard contents.
            logger.info { "History quick paste id=${pasteData.id} type=${pasteData.getType()}" }
            pasteboardService
                .tryWritePasteboard(
                    pasteData = pasteData,
                    localOnly = true,
                    updateCreateTime = true,
                    commit = commit,
                ).getOrNull() != null
        }
        val originalAction =
            (desktopAppWindowManager as? com.destroyedteam.nemessixpaste.app.MacAppWindowManager)
                ?.createSearchPasteActionWithInterop(
                    pasteData,
                    preparePaste,
                    onInteropDelivered = { pasteboardService.updatePasteRecency(it) },
                )
                ?: desktopAppWindowManager.createSearchPasteAction(1, preparePaste)
        val action =
            macPasteDecisionController?.createPasteAction(pasteData, originalAction = originalAction) ?: originalAction
        menuScope.launch { action() }
    }

    private fun resolveSequentialP6StepsIfNeeded(pasteData: PasteData): List<PasteItem>? {
        if (!NemessixCoreBridge.isAvailable) return null
        val isExplicitComposite =
            pasteData
                .getPasteAppearItems()
                .any { it.extraInfo?.containsKey(CompositeClipboardService.COMPOSITE_DOCUMENT_V1) == true }
        if (!isExplicitComposite) return null
        val targetApp = (desktopAppWindowManager.getPrevAppName() as? StateFlow<String?>)?.value ?: return null
        val platform = runCatching { getPlatformUtils().platform }.getOrNull() ?: return null
        val targetOs =
            when {
                platform.isMacos() -> TargetOs.MACOS
                platform.isWindows() -> TargetOs.WINDOWS
                else -> TargetOs.LINUX
            }
        val steps = compositeService.buildSequentialSteps(pasteData)
        if (steps.size <= 1) return null
        val plan =
            NemessixCoreBridge
                .planPaste(
                    PastePlanRequest(
                        os = targetOs,
                        appName = targetApp,
                        content =
                            CompositeContentSummary(
                                hasText = steps.any { it.getPasteType().isText() },
                                imageCount = steps.count { it.getPasteType().isImage() },
                                fileCount = steps.count { it.getPasteType().isFile() },
                                linkCount = 0,
                                totalBlocks = steps.size,
                            ),
                    ),
                ).getOrNull() ?: return null
        return if (plan.deliveryMode == PasteDeliveryMode.SEQUENTIAL_STEPS) steps else null
    }

    fun mergeItemsIntoComposite(items: List<PasteData>) {
        if (items.size < 2) return
        menuScope.launch {
            compositeService
                .mergeIntoComposite(items, appInfo.appInstanceId)
                .onSuccess { merged ->
                    val newId = pasteDao.createPasteData(merged, PasteState.LOADED)
                    if (newId > 0) {
                        taskSubmitter.submit {
                            addSyncTask(
                                id = newId,
                                fileSize = merged.size,
                                appInstanceId = appInfo.appInstanceId,
                            )
                        }
                    }
                    notificationManager.sendNotification(
                        title = { it.getText("save_successful") },
                        messageType = MessageType.Success,
                    )
                }.onFailure {
                    notificationManager.sendNotification(
                        title = { it.getText("save_failed") },
                        messageType = MessageType.Error,
                    )
                }
        }
    }

    fun pasteAsLongImage(
        pasteData: PasteData,
        fromSearchWindow: Boolean,
    ) {
        menuScope.launch {
            val imageItem = compositeService.buildLongImagePasteItem(pasteData).getOrNull()
            if (imageItem == null) {
                notificationManager.sendNotification(
                    title = { it.getText("copy_failed") },
                    messageType = MessageType.Error,
                )
                return@launch
            }
            val transient =
                PasteData(
                    id = -1L,
                    appInstanceId = appInfo.appInstanceId,
                    pasteAppearItem = imageItem,
                    pasteCollection = PasteCollection(emptyList()),
                    pasteType = PasteType.IMAGE_TYPE.type,
                    size = imageItem.size,
                    hash = imageItem.hash,
                    pasteState = PasteState.LOADED,
                )
            val action =
                if (fromSearchWindow) {
                    (desktopAppWindowManager as? com.destroyedteam.nemessixpaste.app.MacAppWindowManager)
                        ?.createSearchPasteActionWithInterop(
                            transient,
                            preparePaste = { _, commit ->
                                pasteboardService
                                    .tryWritePasteboard(
                                        pasteData = transient,
                                        localOnly = true,
                                        primary = true,
                                        commit = commit,
                                    ).getOrNull() != null
                            },
                            onInteropDelivered = { pasteboardService.updatePasteRecency(pasteData) },
                        )
                        ?: desktopAppWindowManager.createSearchPasteAction(1) { _, commit ->
                            pasteboardService
                                .tryWritePasteboard(
                                    pasteData = transient,
                                    localOnly = true,
                                    primary = true,
                                    commit = commit,
                                ).getOrNull() != null
                        }
                } else {
                    val preparePaste: suspend (PasteboardCommit) -> Boolean = { commit ->
                        pasteboardService
                            .tryWritePasteboard(
                                pasteData = transient,
                                localOnly = true,
                                primary = true,
                                commit = commit,
                            ).getOrNull() != null
                    }
                    (desktopAppWindowManager as? com.destroyedteam.nemessixpaste.app.MacAppWindowManager)
                        ?.createMainPasteActionWithInterop(
                            transient,
                            preparePaste,
                            onInteropDelivered = { pasteboardService.updatePasteRecency(pasteData) },
                        )
                        ?: desktopAppWindowManager.createMainPasteAction(preparePaste)
                }
            action()
        }
    }

    fun toggleCollectorMode() {
        compositeCollectorService?.toggle()
    }

    fun cancelCollectorMode() {
        compositeCollectorService?.clear()
    }

    fun addItemToCollector(pasteData: PasteData) {
        val collector = compositeCollectorService ?: return
        if (!collector.state.value.active) {
            collector.start()
        }
        collector.append(pasteData)
    }

    fun finishCollectorMode() {
        val collector = compositeCollectorService ?: return
        menuScope.launch {
            collector
                .finishAndMerge(appInfo.appInstanceId)
                .onSuccess { merged ->
                    val newId = pasteDao.createPasteData(merged, PasteState.LOADED)
                    if (newId > 0) {
                        taskSubmitter.submit {
                            addSyncTask(
                                id = newId,
                                fileSize = merged.size,
                                appInstanceId = appInfo.appInstanceId,
                            )
                        }
                    }
                    notificationManager.sendNotification(
                        title = { it.getText("save_successful") },
                        messageType = MessageType.Success,
                    )
                }.onFailure {
                    notificationManager.sendNotification(
                        title = { it.getText("save_failed") },
                        messageType = MessageType.Error,
                    )
                }
        }
    }

    fun fileMenuItemsProvider(
        pasteData: PasteData,
        pasteItem: PasteItem,
        index: Int = 0,
    ): () -> List<ContextMenuItem> =
        {
            buildList {
                add(
                    ContextMenuItem(copywriter.getText("copy")) {
                        copySingleFile(
                            id = pasteData.id,
                            pasteItem = pasteItem,
                        )
                    },
                )
                if (appFileChooser != null && pasteItem is PasteFiles) {
                    val path = pasteItem.getFilePaths(userDataPathProvider).getOrNull(index)
                    if (path != null) {
                        val file = path.toFile()
                        val ext = file.extension.lowercase().ifBlank { null }
                        add(
                            ContextMenuItem(copywriter.getText("save_as")) {
                                saveSubItemAs(
                                    ExtractedSubItem(
                                        id = "single-$index",
                                        kind = if (file.isDirectory) SubItemKind.DIRECTORY else SubItemKind.FILE,
                                        displayName = file.name,
                                        extension = if (file.isDirectory) null else ext,
                                        sizeBytes = if (file.isFile) file.length() else null,
                                        sourceLabel = "File",
                                        payload = SubItemPayload.LocalPath(path = path, isDirectory = file.isDirectory),
                                        sourceIndex = index,
                                    ),
                                )
                            },
                        )
                    }
                }
                add(
                    ContextMenuItem(copywriter.getText("open")) {
                        openPasteData(pasteData, index)
                    },
                )
            }
        }

    fun copyPlainText(text: String) {
        if (text.isEmpty()) return
        menuScope.launch {
            pasteboardService
                .tryWritePasteboard(
                    pasteItem = createTextPasteItem(text = text),
                    localOnly = true,
                ).onSuccess {
                    notificationManager.sendNotification(
                        title = { it.getText("copy_successful") },
                        messageType = MessageType.Success,
                    )
                }.onFailure {
                    notificationManager.sendNotification(
                        title = { it.getText("copy_failed") },
                        messageType = MessageType.Error,
                    )
                }
        }
    }

    fun savePlainTextAsNewClip(text: String) {
        if (text.isEmpty()) return
        menuScope.launch {
            pasteboardService
                .tryWritePasteboard(
                    pasteItem = createTextPasteItem(text = text),
                    localOnly = false,
                ).onSuccess {
                    notificationManager.sendNotification(
                        title = { it.getText("save_successful") },
                        messageType = MessageType.Success,
                    )
                }.onFailure {
                    notificationManager.sendNotification(
                        title = { it.getText("save_failed") },
                        messageType = MessageType.Error,
                    )
                }
        }
    }

    fun quickPastePlainText(
        text: String,
        fromSearchWindow: Boolean,
    ) {
        if (text.isEmpty()) return
        val textItem = createTextPasteItem(text = text)
        val transientPasteData =
            PasteData(
                id = -1L,
                appInstanceId = appInfo.appInstanceId,
                pasteAppearItem = textItem,
                pasteCollection = PasteCollection(emptyList()),
                pasteType = PasteType.TEXT_TYPE.type,
                size = textItem.size,
                hash = textItem.hash,
                pasteState = PasteState.LOADED,
            )
        val action =
            if (fromSearchWindow) {
                (desktopAppWindowManager as? com.destroyedteam.nemessixpaste.app.MacAppWindowManager)
                    ?.createSearchPasteActionWithInterop(
                        transientPasteData,
                        preparePaste = { _, commit ->
                            pasteboardService
                                .tryWritePasteboard(
                                    pasteData = transientPasteData,
                                    localOnly = true,
                                    primary = true,
                                    commit = commit,
                                ).getOrNull() != null
                        },
                        onInteropDelivered = { pasteboardService.updatePasteRecency(it) },
                    )
                    ?: desktopAppWindowManager.createSearchPasteAction(1) { _, commit ->
                        pasteboardService
                            .tryWritePasteboard(
                                pasteData = transientPasteData,
                                localOnly = true,
                                primary = true,
                                commit = commit,
                            ).getOrNull() != null
                    }
            } else {
                val preparePaste: suspend (PasteboardCommit) -> Boolean = { commit ->
                    pasteboardService
                        .tryWritePasteboard(
                            pasteData = transientPasteData,
                            localOnly = true,
                            primary = true,
                            commit = commit,
                        ).getOrNull() != null
                }
                (desktopAppWindowManager as? com.destroyedteam.nemessixpaste.app.MacAppWindowManager)
                    ?.createMainPasteActionWithInterop(
                        transientPasteData,
                        preparePaste,
                        onInteropDelivered = { pasteboardService.updatePasteRecency(transientPasteData) },
                    )
                    ?: desktopAppWindowManager.createMainPasteAction(preparePaste)
            }
        menuScope.launch { action() }
    }

    fun openUrlExternally(url: String) {
        uiSupport.openUrlInBrowser(url)
    }

    fun openBigBang(
        pasteData: PasteData,
        overrideText: String? = null,
    ) {
        desktopAppWindowManager.showBubbleWindow(
            pasteId = pasteData.id,
            initialTab = DesktopAppWindowManager.BubbleWindowTab.BIG_BANG,
            overrideText = overrideText,
        )
    }

    fun openSubItemInspector(pasteData: PasteData) {
        desktopAppWindowManager.showBubbleWindow(
            pasteId = pasteData.id,
            initialTab = DesktopAppWindowManager.BubbleWindowTab.SUB_ITEMS,
        )
    }

    fun ocrAndOpenBigBang(pasteData: PasteData) {
        menuScope.launch {
            val extracted =
                pasteData
                    .getPasteItem(ImagesPasteItem::class)
                    ?.getFilePaths(userDataPathProvider)
                    ?.mapNotNull { path -> ocrModule.extractText(path).getOrNull() }
                    ?.filter { it.isNotBlank() }
                    ?.joinToString(separator = "\n")
            if (!extracted.isNullOrBlank()) {
                openBigBang(pasteData, overrideText = extracted)
            } else {
                notificationManager.sendNotification(
                    title = { it.getText("ocr_no_text_found") },
                    messageType = MessageType.Warning,
                )
            }
        }
    }

    fun ocrSubItemForBigBang(
        subItem: ExtractedSubItem,
        onResult: (String) -> Unit,
    ) {
        menuScope.launch {
            var tempFile: File? = null
            try {
                val targetPath: Path? =
                    when (val p = subItem.payload) {
                        is SubItemPayload.LocalPath -> p.path
                        is SubItemPayload.InMemoryBytes -> {
                            val ext = subItem.extension ?: "png"
                            val tmp = Files.createTempFile("nemessix-ocr-", ".$ext").toFile()
                            tmp.writeBytes(p.bytes)
                            tempFile = tmp
                            tmp.toOkioPath()
                        }
                        else -> null
                    }
                val text = targetPath?.let { ocrModule.extractText(it).getOrNull() }?.trim()
                if (!text.isNullOrEmpty()) {
                    onResult(text)
                } else {
                    notificationManager.sendNotification(
                        title = { it.getText("ocr_no_text_found") },
                        messageType = MessageType.Warning,
                    )
                }
            } finally {
                tempFile?.delete()
            }
        }
    }

    fun savePasteDataAs(pasteData: PasteData) {
        val candidate = extractor.primarySaveCandidate(pasteData)
        if (candidate != null) {
            saveSubItemAs(candidate)
        } else {
            saveAllSubItemsToFolder(pasteData)
        }
    }

    fun saveAllSubItemsToFolder(pasteData: PasteData) {
        val items = extractor.extractAll(pasteData)
        if (items.isNotEmpty()) {
            saveSubItemsToFolder(items)
        }
    }

    fun saveSubItemAs(subItem: ExtractedSubItem) {
        val chooser = appFileChooser ?: return
        if (subItem.kind == SubItemKind.DIRECTORY) {
            saveSubItemsToFolder(listOf(subItem))
            return
        }
        val (suggestedName, ext) =
            SubItemExtractorService.splitNameAndExtension(subItem.displayName, subItem.extension)
        chooser.openFileSaver(
            suggestedName = suggestedName,
            defaultExtension = ext,
        ) { targetPath ->
            menuScope.launch {
                extractor
                    .writeSubItemTo(subItem, targetPath.toFile())
                    .onSuccess {
                        notificationManager.sendNotification(
                            title = { it.getText("save_successful") },
                            messageType = MessageType.Success,
                        )
                    }.onFailure {
                        notificationManager.sendNotification(
                            title = { it.getText("save_failed") },
                            messageType = MessageType.Error,
                        )
                    }
            }
        }
    }

    fun saveSubItemsToFolder(subItems: List<ExtractedSubItem>) {
        val chooser = appFileChooser ?: return
        if (subItems.isEmpty()) return
        chooser.openFileChooser(
            fileSelectionMode = FileSelectionMode.DIRECTORY_ONLY,
        ) { chosen ->
            val dir = (chosen as? Path)?.toFile() ?: return@openFileChooser
            menuScope.launch {
                extractor
                    .exportSubItemsToDirectory(subItems, dir)
                    .onSuccess {
                        notificationManager.sendNotification(
                            title = { it.getText("save_successful") },
                            messageType = MessageType.Success,
                        )
                    }.onFailure {
                        notificationManager.sendNotification(
                            title = { it.getText("save_failed") },
                            messageType = MessageType.Error,
                        )
                    }
            }
        }
    }

    fun copyExtractedSubItems(subItems: List<ExtractedSubItem>) {
        if (subItems.isEmpty()) return
        menuScope.launch {
            val pasteItem = extractor.buildPasteItemForSubItems(subItems)
            if (pasteItem == null) {
                notificationManager.sendNotification(
                    title = { it.getText("copy_failed") },
                    messageType = MessageType.Error,
                )
                return@launch
            }
            pasteboardService
                .tryWritePasteboard(
                    pasteItem = pasteItem,
                    localOnly = true,
                ).onSuccess {
                    notificationManager.sendNotification(
                        title = { it.getText("copy_successful") },
                        messageType = MessageType.Success,
                    )
                }.onFailure {
                    notificationManager.sendNotification(
                        title = { it.getText("copy_failed") },
                        messageType = MessageType.Error,
                    )
                }
        }
    }

    fun openExtractedSubItem(subItem: ExtractedSubItem) {
        when (val p = subItem.payload) {
            is SubItemPayload.LocalPath -> uiSupport.openFile(p.path)
            is SubItemPayload.RemoteUrl -> uiSupport.openUrlInBrowser(p.url)
            else -> Unit
        }
    }

    /**
     * Pastes extracted sub-items into the previously focused application.
     *
     * Freezes the active search focus session synchronously on click (matching
     * [quickPastePlainText]) and builds the combined transient [PasteData] off EDT when the
     * frozen action executes, so Bubble's SUB_ITEMS tab never races passive focus loss.
     */
    fun pasteExtractedSubItems(
        subItems: List<ExtractedSubItem>,
        fromSearchWindow: Boolean,
    ) {
        if (subItems.isEmpty()) return
        val buildLock = Any()
        var buildAttempted = false
        var cachedTransientData: PasteData? = null
        val resolveTransientPasteData: () -> PasteData? = {
            synchronized(buildLock) {
                if (!buildAttempted) {
                    buildAttempted = true
                    cachedTransientData =
                        runCatching { extractor.buildPasteItemForSubItems(subItems) }
                            .onFailure {
                                logger.warn(it) { "Failed to materialize extracted sub-items for paste" }
                            }.getOrNull()
                            ?.let { pasteItem ->
                                PasteData(
                                    id = -1L,
                                    appInstanceId = appInfo.appInstanceId,
                                    pasteAppearItem = pasteItem,
                                    pasteCollection = PasteCollection(emptyList()),
                                    pasteType = pasteItem.getPasteType().type,
                                    size = pasteItem.size,
                                    hash = pasteItem.hash,
                                    pasteState = PasteState.LOADED,
                                )
                            }
                }
                cachedTransientData
            }
        }
        val prepareSubItemPaste: suspend (PasteboardCommit) -> Boolean = { commit ->
            val transientPasteData = resolveTransientPasteData()
            if (transientPasteData == null) {
                notificationManager.sendNotification(
                    title = { it.getText("paste_failed") },
                    messageType = MessageType.Error,
                )
                false
            } else {
                pasteboardService
                    .tryWritePasteboard(
                        pasteData = transientPasteData,
                        localOnly = true,
                        primary = true,
                        commit = commit,
                    ).getOrNull() != null
            }
        }
        val action =
            if (fromSearchWindow) {
                (desktopAppWindowManager as? com.destroyedteam.nemessixpaste.app.MacAppWindowManager)
                    ?.createSearchPasteActionWithInterop(
                        pasteDataProvider = resolveTransientPasteData,
                        preparePaste = { _, commit -> prepareSubItemPaste(commit) },
                        onInteropDelivered = { pasteboardService.updatePasteRecency(it) },
                    )
                    ?: desktopAppWindowManager.createSearchPasteAction(1) { _, commit ->
                        prepareSubItemPaste(commit)
                    }
            } else {
                (desktopAppWindowManager as? com.destroyedteam.nemessixpaste.app.MacAppWindowManager)
                    ?.createMainPasteActionWithInterop(
                        pasteDataProvider = resolveTransientPasteData,
                        preparePaste = prepareSubItemPaste,
                        onInteropDelivered = {
                            resolveTransientPasteData()?.let { pasteboardService.updatePasteRecency(it) }
                        },
                    )
                    ?: desktopAppWindowManager.createMainPasteAction(prepareSubItemPaste)
            }
        menuScope.launch { action() }
    }

    private fun createCopyContextMenuItem(pasteData: PasteData): ContextMenuItem =
        ContextMenuItem(copywriter.getText("copy")) {
            copyPasteData(pasteData)
        }

    private fun createPlainTextPasteMenuItem(
        pasteData: PasteData,
        fromSearchWindow: Boolean,
    ): ContextMenuItem =
        ContextMenuItem(copywriter.getText("paste_plain_text")) {
            // Freeze ownership when the menu action is submitted, not after an IO queue delay.
            val action =
                if (fromSearchWindow) {
                    (desktopAppWindowManager as? com.destroyedteam.nemessixpaste.app.MacAppWindowManager)
                        ?.createSearchPasteActionWithInterop(
                            pasteDataProvider = { pasteData.asPlainTextPaste() },
                            preparePaste = { _, commit -> writePlainText(pasteData, commit) },
                            onInteropDelivered = { pasteboardService.updatePasteRecency(pasteData) },
                        )
                        ?: desktopAppWindowManager.createSearchPasteAction(
                            1,
                        ) { _, commit -> writePlainText(pasteData, commit) }
                } else {
                    (desktopAppWindowManager as? com.destroyedteam.nemessixpaste.app.MacAppWindowManager)
                        ?.createMainPasteActionWithInterop(
                            pasteDataProvider = { pasteData.asPlainTextPaste() },
                            preparePaste = { commit -> writePlainText(pasteData, commit) },
                            onInteropDelivered = { pasteboardService.updatePasteRecency(pasteData) },
                        )
                        ?: desktopAppWindowManager.createMainPasteAction { commit -> writePlainText(pasteData, commit) }
                }
            val submittedAction =
                if (fromSearchWindow && macPasteDecisionController != null) {
                    macPasteDecisionController.createPasteAction(
                        pasteData,
                        explicitPlain = true,
                        originalAction = action,
                    )
                } else {
                    action
                }
            menuScope.launch { submittedAction() }
        }

    private suspend fun writePlainText(
        pasteData: PasteData,
        commit: PasteboardCommit,
    ): Boolean {
        val result =
            try {
                val plainText = requireNotNull(pasteData.asPlainTextPaste()) { "No plain text representation" }
                pasteboardService.tryWritePasteboard(
                    pasteData = plainText,
                    localOnly = true,
                    primary = true,
                    updateCreateTime = true,
                    commit = commit,
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                Result.failure<Unit?>(IllegalStateException("Unable to prepare plain text"))
            }
        // The pasteboard API uses success(null) for "producer had no writable flavor".
        // That is not permission to inject Cmd/Ctrl+V against whatever was there before.
        val prepared = result.isSuccess && result.getOrNull() != null
        if (!prepared) {
            // Do not log payloads or parse exceptions that might embed HTML/URLs.
            logger.warn { "Plain text paste failed id=${pasteData.id} type=${pasteData.getType()}" }
            notificationManager.sendNotification(
                title = { it.getText("copy_failed") },
                messageType = MessageType.Error,
            )
        }
        return prepared
    }

    private fun createCutContextMenuItem(pasteData: PasteData): ContextMenuItem =
        ContextMenuItem(copywriter.getText("cut")) {
            cutPasteData(pasteData)
        }

    private fun createDeleteContextMenuItem(pasteData: PasteData): ContextMenuItem =
        ContextMenuItem(copywriter.getText("delete")) {
            deletePasteData(pasteData)
        }

    private fun createEditContextMenuItem(pasteData: PasteData): ContextMenuItem =
        ContextMenuItem(copywriter.getText("edit")) {
            openPasteData(pasteData)
        }

    private fun createPinTagMenuItem(pasteData: PasteData): ContextMenuItem =
        ContextMenuGroup(copywriter.getText("pin")) {
            val tagList = pasteSearchViewModel.tagList.value
            if (tagList.isEmpty()) {
                listOf(
                    ContextMenuItem(copywriter.getText("empty")) {
                    },
                )
            } else {
                val tagIdList = pasteTagDao.getPasteTagsBlock(pasteData.id)

                tagList.map { tag ->
                    MaterialContextMenuItem(
                        label = tag.name,
                        onClick = {
                            if (appControl.isPinTagEnabled()) {
                                pasteTagDao.switchPinPasteTagBlock(pasteData.id, tag.id)
                            }
                        },
                        leadingIcon = {
                            Box(
                                modifier =
                                    Modifier
                                        .size(small)
                                        .background(color = Color(tag.color.toInt()), shape = CircleShape),
                            )
                        },
                        trailingIcon = {
                            if (tagIdList.contains(tag.id)) {
                                Icon(
                                    imageVector = MaterialSymbols.Rounded.Check,
                                    contentDescription = "Checked",
                                    tint = AppUIColors.importantColor,
                                )
                            }
                        },
                    )
                }
            }
        }

    private fun createSyncToMenuItem(pasteData: PasteData): ContextMenuItem =
        ContextMenuGroup(copywriter.getText("sync_to")) {
            val connectedDevices =
                syncManager.realTimeSyncRuntimeInfos.value.filter {
                    it.connectState == SyncState.CONNECTED
                }
            if (connectedDevices.isEmpty()) {
                listOf(
                    ContextMenuItem(copywriter.getText("no_connected_devices")) {
                    },
                )
            } else {
                connectedDevices.map { syncRuntimeInfo ->
                    ContextMenuItem(syncRuntimeInfo.getDeviceDisplayName()) {
                        menuScope.launch {
                            taskSubmitter.submit {
                                addSyncTask(
                                    id = pasteData.id,
                                    fileSize = pasteData.size,
                                    appInstanceId = appInfo.appInstanceId,
                                    targetAppInstanceIds = setOf(syncRuntimeInfo.appInstanceId),
                                )
                            }
                        }
                    }
                }
            }
        }

    private fun createExtractTextContextMenuItem(pasteData: PasteData): ContextMenuItem =
        ContextMenuItem(copywriter.getText("extract_text")) {
            menuScope.launch {
                val extractText =
                    pasteData
                        .getPasteItem(ImagesPasteItem::class)
                        ?.getFilePaths(userDataPathProvider)
                        ?.mapNotNull { path ->
                            ocrModule.extractText(path).getOrNull()
                        }?.joinToString(separator = "\n")

                if (!extractText.isNullOrEmpty()) {
                    pasteboardService.tryWritePasteboard(
                        pasteItem = createTextPasteItem(text = extractText),
                        localOnly = false,
                    )
                }
            }
        }

    private fun createOpenContextMenuItem(pasteData: PasteData): ContextMenuItem =
        ContextMenuItem(copywriter.getText("open")) {
            openPasteData(pasteData)
        }

    private fun createSplitWordsMenuItem(pasteData: PasteData): ContextMenuItem =
        ContextMenuItem(copywriter.getText("split_words")) {
            openBigBang(pasteData)
        }

    private fun createOcrSplitWordsMenuItem(pasteData: PasteData): ContextMenuItem =
        ContextMenuItem(copywriter.getText("ocr_and_split_words")) {
            ocrAndOpenBigBang(pasteData)
        }

    private fun createSaveAsMenuItem(pasteData: PasteData): ContextMenuItem =
        ContextMenuItem(copywriter.getText("save_as")) {
            savePasteDataAs(pasteData)
        }

    private fun createInspectExtractMenuItem(pasteData: PasteData): ContextMenuItem =
        ContextMenuItem(copywriter.getText("inspect_and_extract")) {
            openSubItemInspector(pasteData)
        }

    private fun createSaveAllToFolderMenuItem(pasteData: PasteData): ContextMenuItem =
        ContextMenuItem(copywriter.getText("save_all_to_folder")) {
            saveAllSubItemsToFolder(pasteData)
        }

    private fun createLoadingMenuItems(pasteData: PasteData): List<ContextMenuItem> =
        listOf(
            createCopyContextMenuItem(pasteData),
            ContextMenuDivider,
            createDeleteContextMenuItem(pasteData),
        )

    private fun createBaseMenuItems(pasteData: PasteData): List<ContextMenuItem> =
        buildList {
            add(createCopyContextMenuItem(pasteData))
            add(createOpenContextMenuItem(pasteData))
            if (pasteData.getType().isRtf() || pasteData.getType().isUrl()) {
                add(createSplitWordsMenuItem(pasteData))
            }
            if (pasteData.getType().isRtf()) {
                add(createInspectExtractMenuItem(pasteData))
            }
            if (appFileChooser != null && !pasteData.getType().isColor()) {
                add(createSaveAsMenuItem(pasteData))
            }
            add(createPinTagMenuItem(pasteData))
            add(createSyncToMenuItem(pasteData))
            add(ContextMenuDivider)
            add(createDeleteContextMenuItem(pasteData))
        }

    private fun createFileTypeMenuItems(pasteData: PasteData): List<ContextMenuItem> =
        buildList {
            add(createCopyContextMenuItem(pasteData))
            val pasteFiles = pasteData.getPasteItem(PasteFiles::class)
            if (pasteFiles != null && !pasteFiles.isRefFiles()) {
                add(createCutContextMenuItem(pasteData))
            }
            add(createOpenContextMenuItem(pasteData))
            val isMultiOrDir =
                pasteFiles != null && (pasteFiles.count > 1 || pasteFiles.getDirectChildrenCount() > 1)
            add(createInspectExtractMenuItem(pasteData))
            if (appFileChooser != null) {
                if (isMultiOrDir) {
                    add(createSaveAllToFolderMenuItem(pasteData))
                } else {
                    add(createSaveAsMenuItem(pasteData))
                }
            }
            add(createPinTagMenuItem(pasteData))
            add(createSyncToMenuItem(pasteData))
            add(ContextMenuDivider)
            add(createDeleteContextMenuItem(pasteData))
        }

    private fun createTextMenuItems(pasteData: PasteData): List<ContextMenuItem> =
        buildList {
            add(createCopyContextMenuItem(pasteData))
            add(createEditContextMenuItem(pasteData))
            add(createSplitWordsMenuItem(pasteData))
            if (pasteData.getType().isHtml()) {
                add(createInspectExtractMenuItem(pasteData))
            }
            if (appFileChooser != null) {
                add(createSaveAsMenuItem(pasteData))
            }
            add(createPinTagMenuItem(pasteData))
            add(createSyncToMenuItem(pasteData))
            add(ContextMenuDivider)
            add(createDeleteContextMenuItem(pasteData))
        }

    private fun createImageMenuItems(pasteData: PasteData): List<ContextMenuItem> =
        buildList {
            add(createCopyContextMenuItem(pasteData))
            val pasteFiles = pasteData.getPasteItem(PasteFiles::class)
            if (pasteFiles != null && !pasteFiles.isRefFiles()) {
                add(createCutContextMenuItem(pasteData))
            }
            add(createEditContextMenuItem(pasteData))
            add(createOcrSplitWordsMenuItem(pasteData))
            val isStacked = pasteFiles != null && pasteFiles.count > 1
            if (isStacked) {
                add(createInspectExtractMenuItem(pasteData))
            }
            if (appFileChooser != null) {
                if (isStacked) {
                    add(createSaveAllToFolderMenuItem(pasteData))
                } else {
                    add(createSaveAsMenuItem(pasteData))
                }
            }
            add(createPinTagMenuItem(pasteData))
            add(createSyncToMenuItem(pasteData))
            add(ContextMenuDivider)
            add(createDeleteContextMenuItem(pasteData))
        }

    private fun supportsLongImageFallback(pasteData: PasteData): Boolean {
        if (compositeClipboardService == null) return false
        val isComposite =
            pasteData
                .getPasteAppearItems()
                .any { it.extraInfo?.containsKey(CompositeClipboardService.COMPOSITE_DOCUMENT_V1) == true }
        if (isComposite) return true
        val type = pasteData.getType()
        if (type.isRtf()) return true
        if (type.isHtml()) {
            val html =
                pasteData
                    .getPasteItem(com.destroyedteam.nemessixpaste.paste.item.HtmlPasteItem::class)
                    ?.html
                    .orEmpty()
            return html.contains("<img", ignoreCase = true) || html.contains("<svg", ignoreCase = true)
        }
        return false
    }

    private fun createMoreActionsMenuGroup(
        pasteData: PasteData,
        fromSearchWindow: Boolean,
    ): ContextMenuGroup? {
        val subItems =
            buildList {
                if (pasteData.getType().isImage()) {
                    add(createExtractTextContextMenuItem(pasteData))
                }
                if (supportsLongImageFallback(pasteData)) {
                    add(
                        ContextMenuItem(copywriter.getText("paste_as_long_image")) {
                            pasteAsLongImage(pasteData, fromSearchWindow)
                        },
                    )
                }
                val collector = compositeCollectorService
                if (collector != null) {
                    val state = collector.state.value
                    val alreadyCollected = pasteData.id > 0L && state.items.any { it.id == pasteData.id }
                    if (!state.active) {
                        add(
                            ContextMenuItem(copywriter.getText("collector_add_item")) {
                                addItemToCollector(pasteData)
                            },
                        )
                    } else {
                        if (!alreadyCollected) {
                            add(
                                ContextMenuItem("${copywriter.getText("collector_add_item")} (${state.items.size})") {
                                    addItemToCollector(pasteData)
                                },
                            )
                        }
                        if (state.items.size >= 2) {
                            add(
                                ContextMenuItem("${copywriter.getText("collector_finish")} (${state.items.size})") {
                                    finishCollectorMode()
                                },
                            )
                        }
                        add(
                            ContextMenuItem(copywriter.getText("collector_cancel")) {
                                cancelCollectorMode()
                            },
                        )
                    }
                }
            }
        return if (subItems.isEmpty()) {
            null
        } else {
            ContextMenuGroup(copywriter.getText("more_actions")) { subItems }
        }
    }

    fun mainPasteMenuItemsProvider(pasteData: PasteData): () -> List<ContextMenuItem> =
        {
            createPasteMenuItems(pasteData, fromSearchWindow = false)
        }

    fun sidePasteMenuItemsProvider(pasteDataScope: PasteDataScope): () -> List<ContextMenuItem> =
        {
            createPasteMenuItems(pasteDataScope.pasteData, fromSearchWindow = true)
        }

    private fun createPasteMenuItems(
        pasteData: PasteData,
        fromSearchWindow: Boolean,
    ): List<ContextMenuItem> {
        if (pasteData.pasteState == PasteState.LOADING) return createLoadingMenuItems(pasteData)
        val items =
            when (pasteData.getType()) {
                PasteType.TEXT_TYPE, PasteType.HTML_TYPE -> createTextMenuItems(pasteData)
                PasteType.COLOR_TYPE, PasteType.URL_TYPE, PasteType.RTF_TYPE -> createBaseMenuItems(pasteData)
                PasteType.IMAGE_TYPE -> createImageMenuItems(pasteData)
                PasteType.FILE_TYPE -> createFileTypeMenuItems(pasteData)
                else -> createLoadingMenuItems(pasteData)
            }.toMutableList()
        if (pasteData.supportsPlainTextPaste()) {
            items.add(1, createPlainTextPasteMenuItem(pasteData, fromSearchWindow))
        }
        val insertIdx = if (pasteData.supportsPlainTextPaste()) 2 else 1
        val selected = selectedPasteDataProvider?.invoke().orEmpty()
        if (fromSearchWindow && selected.size >= 2) {
            items.add(
                insertIdx,
                ContextMenuItem("${copywriter.getText("merge_into_composite")} (${selected.size})") {
                    mergeItemsIntoComposite(selected)
                },
            )
        }
        // Place secondary synthesis/export items in a clean submenu BEFORE the trailing divider + Delete,
        // preserving the invariant that Delete is always strictly the last destructive menu item.
        val moreGroup = createMoreActionsMenuGroup(pasteData, fromSearchWindow)
        if (moreGroup != null) {
            val dividerIdx = items.indexOfLast { it === ContextMenuDivider }
            if (dividerIdx >= 0) {
                items.add(dividerIdx, moreGroup)
            } else {
                items.add(moreGroup)
            }
        }
        return items
    }
}
