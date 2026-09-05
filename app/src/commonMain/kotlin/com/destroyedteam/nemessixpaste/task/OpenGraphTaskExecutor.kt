package com.destroyedteam.nemessixpaste.task

import com.destroyedteam.nemessixpaste.db.paste.PasteDao
import com.destroyedteam.nemessixpaste.db.task.BaseExtraInfo
import com.destroyedteam.nemessixpaste.db.task.PasteTask
import com.destroyedteam.nemessixpaste.db.task.TaskType
import com.destroyedteam.nemessixpaste.exception.StandardErrorCode
import com.destroyedteam.nemessixpaste.net.clientapi.createFailureResult
import com.destroyedteam.nemessixpaste.rendering.RenderingService
import com.destroyedteam.nemessixpaste.utils.StripedMutex
import com.destroyedteam.nemessixpaste.utils.TaskUtils
import io.github.oshai.kotlinlogging.KotlinLogging

class OpenGraphTaskExecutor(
    lazyUrlRenderingService: Lazy<RenderingService<String>>,
    private val pasteDao: PasteDao,
) : SingleTypeTaskExecutor {

    private val logger = KotlinLogging.logger {}

    override val taskType: Int = TaskType.OPEN_GRAPH_TASK

    private val urlRenderingService = lazyUrlRenderingService.value

    private val mutex = StripedMutex()

    override suspend fun doExecuteTask(pasteTask: PasteTask): PasteTaskResult =
        runCatching {
            pasteTask.pasteDataId?.let { pasteDataId ->
                mutex.withLock(pasteDataId) {
                    pasteDao.getNoDeletePasteData(pasteDataId)?.let { pasteData ->
                        urlRenderingService.render(pasteData)
                    }
                }
            }
            SuccessPasteTaskResult()
        }.getOrElse {
            TaskUtils.createFailurePasteTaskResult(
                logger = logger,
                retryHandler = { false },
                startTime = pasteTask.modifyTime,
                fails =
                    listOf(
                        createFailureResult(
                            StandardErrorCode.OPEN_GRAPH_TASK_FAIL,
                            it,
                        ),
                    ),
                extraInfo = TaskUtils.getExtraInfo(pasteTask, BaseExtraInfo::class),
            )
        }
}
