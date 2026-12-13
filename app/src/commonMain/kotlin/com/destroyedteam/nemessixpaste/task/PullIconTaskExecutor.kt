package com.destroyedteam.nemessixpaste.task

import com.destroyedteam.nemessixpaste.db.paste.PasteDao
import com.destroyedteam.nemessixpaste.db.task.BaseExtraInfo
import com.destroyedteam.nemessixpaste.db.task.PasteTask
import com.destroyedteam.nemessixpaste.db.task.TaskType
import com.destroyedteam.nemessixpaste.exception.ErrorCodeSupplier
import com.destroyedteam.nemessixpaste.exception.StandardErrorCode
import com.destroyedteam.nemessixpaste.net.clientapi.PullClientApi
import com.destroyedteam.nemessixpaste.net.clientapi.SuccessResult
import com.destroyedteam.nemessixpaste.net.clientapi.createFailureResult
import com.destroyedteam.nemessixpaste.path.UserDataPathProvider
import com.destroyedteam.nemessixpaste.sync.SyncManager
import com.destroyedteam.nemessixpaste.syncv4.transport.SyncV4PastePipeline
import com.destroyedteam.nemessixpaste.utils.DateUtils.nowEpochMilliseconds
import com.destroyedteam.nemessixpaste.utils.FileUtils
import com.destroyedteam.nemessixpaste.utils.HostAndPort
import com.destroyedteam.nemessixpaste.utils.StripedMutex
import com.destroyedteam.nemessixpaste.utils.TaskUtils
import com.destroyedteam.nemessixpaste.utils.buildUrl
import com.destroyedteam.nemessixpaste.utils.getFileUtils
import io.github.oshai.kotlinlogging.KotlinLogging
import io.ktor.http.*
import io.ktor.utils.io.*
import okio.Path

class PullIconTaskExecutor(
    private val pasteDao: PasteDao,
    private val userDataPathProvider: UserDataPathProvider,
    private val pullClientApi: PullClientApi,
    private val syncManager: SyncManager,
    private val syncV4PastePipeline: SyncV4PastePipeline? = null,
) : SingleTypeTaskExecutor {

    private val logger = KotlinLogging.logger {}

    private val fileUtils: FileUtils = getFileUtils()

    override val taskType: Int = TaskType.PULL_ICON_TASK

    private val mutex = StripedMutex()

    override suspend fun doExecuteTask(pasteTask: PasteTask): PasteTaskResult {
        val baseExtraInfo: BaseExtraInfo = TaskUtils.getExtraInfo(pasteTask, BaseExtraInfo::class)

        val pasteDataId =
            pasteTask.pasteDataId
                ?: return createFailurePasteTaskResult(
                    baseExtraInfo = baseExtraInfo,
                    errorCodeSupplier = StandardErrorCode.PULL_ICON_TASK_FAIL,
                    errorMessage = "Paste data ID is null",
                )

        return pasteDao.getNoDeletePasteData(pasteDataId)?.let { pasteData ->
            pasteData.source?.let { source ->
                mutex.withLock(source) {
                    runCatching {
                        val appInstanceId = pasteData.appInstanceId
                        val iconPath = userDataPathProvider.resolveIconPath(appInstanceId, source)

                        if (fileUtils.existFile(iconPath)) {
                            return@withLock SuccessPasteTaskResult()
                        }

                        if (syncV4PastePipeline?.isV4Peer(appInstanceId) == true) {
                            val pulled =
                                syncV4PastePipeline.pullIconOverV4(
                                    peerDeviceId = appInstanceId,
                                    source = source,
                                    iconPath = iconPath,
                                    pasteDataId = pasteData.id,
                                )
                            return@withLock if (pulled) {
                                logger.info { "Success to pull icon via SyncGroup v4" }
                                SuccessPasteTaskResult()
                            } else {
                                createFailurePasteTaskResult(
                                    baseExtraInfo = baseExtraInfo,
                                    errorMessage = "Failed to pull icon $source via SyncGroup v4 from $appInstanceId",
                                )
                            }
                        }

                        syncManager.getSyncHandlers()[appInstanceId]?.let { handler ->
                            val port = handler.currentSyncRuntimeInfo.port
                            handler.getConnectHostAddress()?.let { host ->
                                pullIcon(source, appInstanceId, iconPath, host, port, baseExtraInfo)
                            } ?: run {
                                createFailurePasteTaskResult(
                                    baseExtraInfo = baseExtraInfo,
                                    errorCodeSupplier = StandardErrorCode.CANT_GET_SYNC_ADDRESS,
                                    errorMessage = "Failed to get connect host address by $appInstanceId",
                                )
                            }
                        } ?: run {
                            createFailurePasteTaskResult(
                                baseExtraInfo = baseExtraInfo,
                                errorCodeSupplier = StandardErrorCode.PULL_ICON_TASK_FAIL,
                                errorMessage = "Failed to sync paste to $appInstanceId",
                            )
                        }
                    }.getOrElse {
                        createFailurePasteTaskResult(
                            baseExtraInfo = baseExtraInfo,
                            errorCodeSupplier = StandardErrorCode.PULL_ICON_TASK_FAIL,
                            errorMessage = "Failed to pull icon $source, ${it.message}",
                        )
                    }
                }
            }
        } ?: SuccessPasteTaskResult()
    }

    private suspend fun pullIcon(
        source: String,
        targetAppInstanceId: String,
        iconPath: Path,
        host: String,
        port: Int,
        baseExtraInfo: BaseExtraInfo,
    ): PasteTaskResult {
        val hostAndPort = HostAndPort(host, port)
        val toUrl: URLBuilder.() -> Unit = {
            buildUrl(hostAndPort)
        }

        val result = pullClientApi.pullIcon(source, targetAppInstanceId, toUrl)
        return if (result is SuccessResult) {
            val byteReadChannel = result.getResult<ByteReadChannel>()
            fileUtils.writeFile(iconPath, byteReadChannel)

            logger.info { "Success to pull icon" }

            SuccessPasteTaskResult()
        } else {
            createFailurePasteTaskResult(
                baseExtraInfo = baseExtraInfo,
                errorMessage = "Failed to pull icon $source",
            )
        }
    }

    private fun createFailurePasteTaskResult(
        baseExtraInfo: BaseExtraInfo,
        errorCodeSupplier: ErrorCodeSupplier = StandardErrorCode.PULL_ICON_TASK_FAIL,
        errorMessage: String,
    ): FailurePasteTaskResult =
        TaskUtils.createFailurePasteTaskResult(
            logger = logger,
            retryHandler = { baseExtraInfo.executionHistories.size < 2 },
            startTime = nowEpochMilliseconds(),
            fails =
                listOf(
                    createFailureResult(
                        errorCodeSupplier,
                        errorMessage,
                    ),
                ),
            extraInfo = baseExtraInfo,
        )
}
