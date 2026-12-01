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
import com.destroyedteam.nemessixpaste.app.AppInfo
import com.destroyedteam.nemessixpaste.app.AppWindowManager
import com.destroyedteam.nemessixpaste.app.DesktopAppWindowManager
import com.destroyedteam.nemessixpaste.app.WindowTrigger
import com.destroyedteam.nemessixpaste.db.paste.PasteDao
import com.destroyedteam.nemessixpaste.db.paste.PasteTagDao
import com.destroyedteam.nemessixpaste.db.sync.SyncState
import com.destroyedteam.nemessixpaste.i18n.GlobalCopywriter
import com.destroyedteam.nemessixpaste.image.OCRModule
import com.destroyedteam.nemessixpaste.notification.MessageType
import com.destroyedteam.nemessixpaste.notification.NotificationManager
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
) : PasteMenuService {

    companion object {
        private const val CUT_UNDO_DELAY_MS = 60_000L
    }

    private val desktopAppWindowManager = appWindowManager as DesktopAppWindowManager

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
        val action =
            desktopAppWindowManager.createMainPasteAction { commit ->
                pasteboardService
                    .tryWritePasteboard(
                        pasteData = pasteData,
                        localOnly = true,
                        updateCreateTime = true,
                        commit = commit,
                    ).getOrNull() != null
            }
        menuScope.launch { action() }
    }

    override fun quickPasteFromSearchWindow(pasteData: PasteData) {
        val originalAction =
            desktopAppWindowManager.createSearchPasteAction(1) { _, commit ->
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
        val action =
            macPasteDecisionController?.createPasteAction(pasteData, originalAction = originalAction) ?: originalAction
        menuScope.launch { action() }
    }

    fun fileMenuItemsProvider(
        pasteData: PasteData,
        pasteItem: PasteItem,
        index: Int = 0,
    ): () -> List<ContextMenuItem> =
        {
            listOf(
                ContextMenuItem(copywriter.getText("copy")) {
                    copySingleFile(
                        id = pasteData.id,
                        pasteItem = pasteItem,
                    )
                },
                ContextMenuItem(copywriter.getText("open")) {
                    openPasteData(pasteData, index)
                },
            )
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
                    desktopAppWindowManager.createSearchPasteAction(
                        1,
                    ) { _, commit -> writePlainText(pasteData, commit) }
                } else {
                    desktopAppWindowManager.createMainPasteAction { commit -> writePlainText(pasteData, commit) }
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

    private fun createLoadingMenuItems(pasteData: PasteData): List<ContextMenuItem> =
        listOf(
            createCopyContextMenuItem(pasteData),
            ContextMenuDivider,
            createDeleteContextMenuItem(pasteData),
        )

    private fun createBaseMenuItems(pasteData: PasteData): List<ContextMenuItem> =
        listOf(
            createCopyContextMenuItem(pasteData),
            createOpenContextMenuItem(pasteData),
            createPinTagMenuItem(pasteData),
            createSyncToMenuItem(pasteData),
            ContextMenuDivider,
            createDeleteContextMenuItem(pasteData),
        )

    private fun createFileTypeMenuItems(pasteData: PasteData): List<ContextMenuItem> =
        buildList {
            add(createCopyContextMenuItem(pasteData))
            val pasteFiles = pasteData.getPasteItem(PasteFiles::class)
            if (pasteFiles != null && !pasteFiles.isRefFiles()) {
                add(createCutContextMenuItem(pasteData))
            }
            add(createOpenContextMenuItem(pasteData))
            add(createPinTagMenuItem(pasteData))
            add(createSyncToMenuItem(pasteData))
            add(ContextMenuDivider)
            add(createDeleteContextMenuItem(pasteData))
        }

    private fun createTextMenuItems(pasteData: PasteData): List<ContextMenuItem> =
        listOf(
            createCopyContextMenuItem(pasteData),
            createEditContextMenuItem(pasteData),
            createPinTagMenuItem(pasteData),
            createSyncToMenuItem(pasteData),
            ContextMenuDivider,
            createDeleteContextMenuItem(pasteData),
        )

    private fun createImageMenuItems(pasteData: PasteData): List<ContextMenuItem> =
        buildList {
            add(createCopyContextMenuItem(pasteData))
            val pasteFiles = pasteData.getPasteItem(PasteFiles::class)
            if (pasteFiles != null && !pasteFiles.isRefFiles()) {
                add(createCutContextMenuItem(pasteData))
            }
            add(createEditContextMenuItem(pasteData))
            add(createExtractTextContextMenuItem(pasteData))
            add(createPinTagMenuItem(pasteData))
            add(createSyncToMenuItem(pasteData))
            add(ContextMenuDivider)
            add(createDeleteContextMenuItem(pasteData))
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
            }
        return if (pasteData.supportsPlainTextPaste()) {
            items.toMutableList().apply { add(1, createPlainTextPasteMenuItem(pasteData, fromSearchWindow)) }
        } else {
            items
        }
    }
}
