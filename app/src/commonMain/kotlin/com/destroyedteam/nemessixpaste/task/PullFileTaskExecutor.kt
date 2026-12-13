package com.destroyedteam.nemessixpaste.task

import com.destroyedteam.nemessixpaste.db.paste.PasteDao
import com.destroyedteam.nemessixpaste.db.task.PasteTask
import com.destroyedteam.nemessixpaste.db.task.PullExtraInfo
import com.destroyedteam.nemessixpaste.db.task.TaskType
import com.destroyedteam.nemessixpaste.exception.StandardErrorCode
import com.destroyedteam.nemessixpaste.net.clientapi.FailureResult
import com.destroyedteam.nemessixpaste.net.clientapi.createFailureResult
import com.destroyedteam.nemessixpaste.paste.PasteCollection
import com.destroyedteam.nemessixpaste.paste.PasteData
import com.destroyedteam.nemessixpaste.paste.PasteSyncProcessManager
import com.destroyedteam.nemessixpaste.paste.PasteboardService
import com.destroyedteam.nemessixpaste.paste.item.PasteFiles
import com.destroyedteam.nemessixpaste.paste.item.PasteItem
import com.destroyedteam.nemessixpaste.paste.item.getAppFileType
import com.destroyedteam.nemessixpaste.paste.item.getFilePaths
import com.destroyedteam.nemessixpaste.path.UserDataPathProvider
import com.destroyedteam.nemessixpaste.sound.SoundService
import com.destroyedteam.nemessixpaste.sync.FilePullResult
import com.destroyedteam.nemessixpaste.sync.FilePullService
import com.destroyedteam.nemessixpaste.syncv4.transport.SyncV4PastePipeline
import com.destroyedteam.nemessixpaste.utils.DateUtils
import com.destroyedteam.nemessixpaste.utils.DateUtils.nowEpochMilliseconds
import com.destroyedteam.nemessixpaste.utils.FileUtils
import com.destroyedteam.nemessixpaste.utils.TaskUtils
import com.destroyedteam.nemessixpaste.utils.getDateUtils
import com.destroyedteam.nemessixpaste.utils.getFileUtils
import io.github.oshai.kotlinlogging.KotlinLogging

class PullFileTaskExecutor(
    private val filePullService: FilePullService,
    private val pasteDao: PasteDao,
    private val pasteSyncProcessManager: PasteSyncProcessManager<Long>,
    private val pasteboardService: PasteboardService,
    private val soundService: SoundService,
    private val userDataPathProvider: UserDataPathProvider,
    private val syncV4PastePipeline: SyncV4PastePipeline? = null,
) : SingleTypeTaskExecutor {

    companion object PullFileTaskExecutor {

        private val logger = KotlinLogging.logger {}

        private val dateUtils: DateUtils = getDateUtils()

        private val fileUtils: FileUtils = getFileUtils()
    }

    override val taskType: Int = TaskType.PULL_FILE_TASK

    override suspend fun doExecuteTask(pasteTask: PasteTask): PasteTaskResult {
        val pullExtraInfo: PullExtraInfo = TaskUtils.getExtraInfo(pasteTask, PullExtraInfo::class)

        val pasteDataId =
            pasteTask.pasteDataId
                ?: return TaskUtils.createFailurePasteTaskResult(
                    logger = logger,
                    retryHandler = { false },
                    startTime = pasteTask.modifyTime,
                    fails =
                        listOf(
                            createFailureResult(
                                StandardErrorCode.PULL_FILE_TASK_FAIL,
                                "pasteDataId is null",
                            ),
                        ),
                    extraInfo = pullExtraInfo,
                )

        return pasteDao.getNoDeletePasteData(pasteDataId)?.let { pasteData ->
            val fileItems = pasteData.getPasteAppearItems().filter { it is PasteFiles }
            if (fileItems.size != 1) {
                return@let doFailure(
                    pasteData,
                    pullExtraInfo,
                    listOf(
                        createFailureResult(
                            StandardErrorCode.PULL_FILE_TASK_FAIL,
                            "Expected exactly 1 PasteFiles item, got ${fileItems.size}",
                        ),
                    ),
                    pasteTask.modifyTime,
                )
            }

            val pasteFiles = fileItems.first() as PasteFiles

            val result =
                if (syncV4PastePipeline?.isV4Peer(pasteData.appInstanceId) == true) {
                    syncV4PastePipeline.pullFileOverV4(
                        pasteData = pasteData,
                        remotePasteId = pullExtraInfo.id,
                        pasteFiles = pasteFiles,
                        pullChunks = pullExtraInfo.pullChunks,
                    )
                } else {
                    filePullService.pullFiles(
                        appInstanceId = pasteData.appInstanceId,
                        pasteId = pasteData.id,
                        createTime = pasteData.createTime,
                        remotePasteId = pullExtraInfo.id,
                        pasteFiles = pasteFiles,
                        pullChunks = pullExtraInfo.pullChunks,
                    )
                }

            handleResult(result, pasteData, pullExtraInfo, pasteTask.modifyTime)
        } ?: SuccessPasteTaskResult()
    }

    private suspend fun handleResult(
        result: FilePullResult,
        pasteData: PasteData,
        pullExtraInfo: PullExtraInfo,
        startTime: Long,
    ): PasteTaskResult =
        when (result) {
            is FilePullResult.Empty -> SuccessPasteTaskResult()

            is FilePullResult.Success -> {
                if (result.renameMap.isNotEmpty()) {
                    val updatedPasteData = applyRenameMapToPasteData(pasteData, result.renameMap)
                    pasteDao.updateFilePath(updatedPasteData)
                }
                pasteboardService.tryWriteRemotePasteboardWithFile(pasteData.id)
                syncV4PastePipeline?.onLocalFilePasteLoaded(pasteData.id)
                soundService.successSound()
                SuccessPasteTaskResult()
            }

            is FilePullResult.Failure -> {
                pullExtraInfo.pullChunks = result.pullChunks
                doFailure(pasteData, pullExtraInfo, result.failedChunks.values, startTime)
            }

            is FilePullResult.NoSyncHandler -> {
                doFailure(
                    pasteData,
                    pullExtraInfo,
                    listOf(
                        createFailureResult(
                            StandardErrorCode.PULL_FILE_TASK_FAIL,
                            "Failed to get sync handler by ${result.appInstanceId}",
                        ),
                    ),
                    startTime,
                )
            }

            is FilePullResult.NoSyncAddress -> {
                doFailure(
                    pasteData,
                    pullExtraInfo,
                    listOf(
                        createFailureResult(
                            StandardErrorCode.CANT_GET_SYNC_ADDRESS,
                            "Failed to get connect host address by ${result.appInstanceId}",
                        ),
                    ),
                    startTime,
                )
            }
        }

    /**
     * Apply conflict-resolved file renames to the paste data model.
     *
     * When pulling files into a download directory, [FilePullService] may rename files
     * to avoid conflicts (e.g. "a.txt" -> "a (1).txt"). This method propagates those
     * renames into [PasteData.pasteAppearItem] and [PasteData.pasteCollection] so the
     * stored metadata matches the actual filenames on disk.
     */
    private fun applyRenameMapToPasteData(
        pasteData: PasteData,
        renameMap: Map<String, String>,
    ): PasteData {
        val updatedAppearItem =
            (pasteData.pasteAppearItem as? PasteFiles)?.applyRenameMap(renameMap) as? PasteItem
                ?: pasteData.pasteAppearItem
        val updatedCollectionItems =
            pasteData.pasteCollection.pasteItems.map { item ->
                (item as? PasteFiles)?.applyRenameMap(renameMap) as? PasteItem ?: item
            }
        return pasteData.copy(
            pasteAppearItem = updatedAppearItem,
            pasteCollection = PasteCollection(updatedCollectionItems),
        )
    }

    private suspend fun doFailure(
        pasteData: PasteData,
        pullExtraInfo: PullExtraInfo,
        fails: Collection<FailureResult>,
        startTime: Long = nowEpochMilliseconds(),
    ): PasteTaskResult {
        val needRetry = pullExtraInfo.executionHistories.size < 3

        if (!needRetry) {
            logger.error { "exist pull chunk fail" }
            pasteSyncProcessManager.cleanProcess(pasteData.id)
            cleanupPullFiles(pasteData)
            pasteDao.markDeletePasteData(pasteData.id)
            soundService.errorSound()
        }

        return TaskUtils.createFailurePasteTaskResult(
            logger = logger,
            retryHandler = { needRetry },
            startTime = startTime,
            fails = fails,
            extraInfo = pullExtraInfo,
        )
    }

    private fun cleanupPullFiles(pasteData: PasteData) {
        runCatching {
            val fileItems = pasteData.getPasteAppearItems().filterIsInstance<PasteFiles>()
            for (pasteFiles in fileItems) {
                if (pasteFiles.basePath == null) {
                    // Managed storage: delete the paste directory
                    val dateString =
                        dateUtils.getYMD(
                            dateUtils.epochMillisecondsToLocalDateTime(pasteData.createTime),
                        )
                    val basePath =
                        userDataPathProvider
                            .resolve(appFileType = pasteFiles.getAppFileType())
                            .resolve(pasteData.appInstanceId)
                            .resolve(dateString)
                            .resolve(pasteData.id.toString())
                    fileUtils.fileSystem.deleteRecursively(basePath)
                } else {
                    // Download directory: delete individual pre-allocated files
                    for (filePath in pasteFiles.getFilePaths(userDataPathProvider)) {
                        fileUtils.deleteFile(filePath)
                    }
                }
            }
        }.onFailure { e ->
            logger.warn(e) { "Failed to clean up pull files" }
        }
    }
}
