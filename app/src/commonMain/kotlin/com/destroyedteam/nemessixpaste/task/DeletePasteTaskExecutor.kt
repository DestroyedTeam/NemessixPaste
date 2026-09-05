package com.destroyedteam.nemessixpaste.task

import com.destroyedteam.nemessixpaste.db.paste.PasteDao
import com.destroyedteam.nemessixpaste.db.task.BaseExtraInfo
import com.destroyedteam.nemessixpaste.db.task.PasteTask
import com.destroyedteam.nemessixpaste.db.task.TaskType
import com.destroyedteam.nemessixpaste.exception.StandardErrorCode
import com.destroyedteam.nemessixpaste.net.clientapi.createFailureResult
import com.destroyedteam.nemessixpaste.utils.StripedMutex
import com.destroyedteam.nemessixpaste.utils.TaskUtils
import io.github.oshai.kotlinlogging.KotlinLogging

class DeletePasteTaskExecutor(
    private val pasteDao: PasteDao,
) : SingleTypeTaskExecutor {

    private val logger = KotlinLogging.logger {}

    override val taskType: Int = TaskType.DELETE_PASTE_TASK

    private val mutex = StripedMutex()

    override suspend fun doExecuteTask(pasteTask: PasteTask): PasteTaskResult =
        runCatching {
            pasteTask.pasteDataId?.let { pasteDataId ->
                mutex.withLock(pasteDataId) {
                    pasteDao.deletePasteData(pasteDataId)
                }
            }
            SuccessPasteTaskResult()
        }.getOrElse {
            TaskUtils.createFailurePasteTaskResult(
                logger = logger,
                retryHandler = { false },
                startTime = pasteTask.modifyTime,
                fails = listOf(createFailureResult(StandardErrorCode.DELETE_TASK_FAIL, it)),
                extraInfo = TaskUtils.getExtraInfo(pasteTask, BaseExtraInfo::class),
            )
        }
}
