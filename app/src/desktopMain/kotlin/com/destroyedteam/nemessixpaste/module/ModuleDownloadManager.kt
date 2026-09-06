package com.destroyedteam.nemessixpaste.module

import com.destroyedteam.nemessixpaste.module.ModuleDownloadManager.Companion.dateUtils
import com.destroyedteam.nemessixpaste.net.DownloadProgressListener
import com.destroyedteam.nemessixpaste.net.ResourcesClient
import com.destroyedteam.nemessixpaste.utils.getDateUtils
import com.destroyedteam.nemessixpaste.utils.getFileUtils
import com.destroyedteam.nemessixpaste.utils.ioDispatcher
import com.destroyedteam.nemessixpaste.utils.namedScope
import io.github.oshai.kotlinlogging.KotlinLogging
import io.ktor.http.*
import io.ktor.util.collections.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class ModuleDownloadManager(
    private val moduleManager: ModuleManager,
    private val resourcesClient: ResourcesClient,
    private val downloadScope: CoroutineScope = namedScope(ioDispatcher, "ModuleDownloadManager"),
) {

    companion object Companion {

        val dateUtils = getDateUtils()

        val fileUtils = getFileUtils()
    }

    private val logger = KotlinLogging.logger {}

    private val moduleDownloadStates = ConcurrentMap<String, MutableStateFlow<ModuleDownloadState>>()

    private val downloadTasks = ConcurrentMap<String, DownloadTask>()

    private val downloadLock = Any()

    // Registry mutations and callbacks share one lock. A cancelled attempt must not
    // overwrite a retry's state or remove its job when its finally block arrives late.
    private val downloadJobs = mutableMapOf<String, Job>()

    fun downloadFile(task: DownloadTask): Unit =
        synchronized(downloadLock) {
            if (downloadJobs.containsKey(task.id)) return@synchronized
            getModuleDownloadState(task.moduleId)
            downloadTasks[task.id] = task

            updateDownloadState(
                task.id,
                DownloadState.Downloading(
                    DownloadProgress(
                        taskId = task.id,
                        fileName = task.fileName,
                        downloadedBytes = 0,
                        totalBytes = null,
                        progress = 0f,
                        speed = 0L,
                        remainingTime = 0L,
                    ),
                ),
            )

            lateinit var job: Job
            var finished = false

            fun publish(state: DownloadState) {
                synchronized(downloadLock) {
                    if (downloadJobs[task.id] !== job || finished) return@synchronized
                    if (state !is DownloadState.Downloading) finished = true
                    updateDownloadState(task.id, state)
                }
            }
            val tracker = DownloadTracker(task, ::publish)

            job =
                downloadScope.launch(start = CoroutineStart.LAZY) {
                    try {
                        fileUtils.createDir(task.savePath)
                        val filePath = task.savePath.resolve(task.fileName)

                        val progressListener =
                            object : DownloadProgressListener {
                                override fun onProgress(
                                    bytesRead: Long,
                                    contentLength: Long?,
                                ) {
                                    synchronized(downloadLock) {
                                        if (downloadJobs[task.id] === job && isActive && !finished) {
                                            tracker.updateProgress(bytesRead, contentLength)
                                        }
                                    }
                                }

                                override fun onSuccess() {
                                    logger.info { "Successfully downloaded ${task.fileName}" }
                                    val completedState =
                                        DownloadState.Completed(
                                            task.id,
                                            filePath,
                                        )
                                    publish(completedState)
                                }

                                override fun onFailure(
                                    httpStatusCode: HttpStatusCode,
                                    throwable: Throwable?,
                                ) {
                                    val error = throwable ?: Exception("HTTP Error: ${httpStatusCode.value}")
                                    logger.error(error) { "Download failed for task ${task.id}" }
                                    // Ktor may cancel the response channel for a request timeout.
                                    // That is a failed download, not a user-cancelled parent job.
                                    if (!isActive) {
                                        publish(DownloadState.Cancelled(task.id))
                                    } else {
                                        publish(DownloadState.Failed(task.id, error))
                                    }
                                }
                            }

                        resourcesClient.download(task.url, filePath, progressListener)
                    } catch (e: Exception) {
                        if (!isActive) {
                            publish(DownloadState.Cancelled(task.id))
                        } else {
                            logger.error(e) { "Download failed for task ${task.id}" }
                            publish(DownloadState.Failed(task.id, e))
                        }
                    } finally {
                        synchronized(downloadLock) {
                            if (downloadJobs[task.id] === job) downloadJobs.remove(task.id)
                        }
                    }
                }
            // Lazy start also makes immediate/Unconfined downloads see their own registry entry.
            downloadJobs[task.id] = job
            job.start()
        }

    fun cancelDownload(taskId: String): Unit =
        synchronized(downloadLock) {
            val job = downloadJobs.remove(taskId) ?: return@synchronized
            job.cancel()

            val cancelledState = DownloadState.Cancelled(taskId)
            updateDownloadState(taskId, cancelledState)
        }

    fun removeDownload(
        moduleId: String,
        taskId: String,
    ): Unit =
        synchronized(downloadLock) {
            downloadJobs.remove(taskId)?.cancel()
            val idleState = DownloadState.Idle(taskId)
            updateDownloadState(moduleId, taskId, idleState)
            moduleManager.getModuleById(moduleId)?.let { module ->
                module.getFilePath(taskId)?.let { filePath ->
                    fileUtils.deleteFile(filePath)
                }
            }
        }

    fun getModuleDownloadState(moduleId: String): StateFlow<ModuleDownloadState> =
        moduleDownloadStates.getOrPut(moduleId) {
            moduleManager.getModuleById(moduleId)?.let { module ->
                MutableStateFlow(module.getModuleInitDownloadState())
            } ?: run {
                MutableStateFlow(
                    ModuleDownloadState(
                        moduleId = moduleId,
                        totalFiles = 0,
                        completedFiles = 0,
                        fileStates = mapOf(),
                    ),
                )
            }
        }

    fun updateDownloadState(
        taskId: String,
        state: DownloadState,
    ) {
        downloadTasks[taskId]?.moduleId?.let { moduleId ->
            updateDownloadState(moduleId, taskId, state)
        }
    }

    fun updateDownloadState(
        moduleId: String,
        taskId: String,
        state: DownloadState,
    ) {
        moduleDownloadStates[moduleId]?.let { moduleStateFlow ->
            moduleStateFlow.update { currentModuleState ->
                val updatedFileStates = currentModuleState.fileStates + (taskId to state)
                val completedFiles = updatedFileStates.values.count { it is DownloadState.Completed }
                currentModuleState.copy(
                    completedFiles = completedFiles,
                    fileStates = updatedFileStates,
                )
            }
        }
    }
}

private class DownloadTracker(
    val task: DownloadTask,
    val onStateUpdate: (DownloadState) -> Unit,
) {
    var lastUpdateTime = dateUtils.nowEpochMilliseconds()
    var lastDownloadedBytes = 0L
    var totalBytes = 0L

    fun updateProgress(
        downloadedBytes: Long,
        contentLength: Long?,
    ) {
        if (contentLength != null) {
            totalBytes = contentLength
        }

        val currentTime = dateUtils.nowEpochMilliseconds()
        val timeDiff = currentTime - lastUpdateTime

        if (timeDiff >= 500 || downloadedBytes == totalBytes) {
            val speed =
                calculateSpeed(
                    downloadedBytes - lastDownloadedBytes,
                    timeDiff,
                )
            val remainingTime =
                calculateRemainingTime(
                    totalBytes - downloadedBytes,
                    speed,
                )

            val progress =
                DownloadProgress(
                    taskId = task.id,
                    fileName = task.fileName,
                    downloadedBytes = downloadedBytes,
                    totalBytes = totalBytes,
                    progress = if (totalBytes > 0) downloadedBytes.toFloat() / totalBytes else 0f,
                    speed = speed,
                    remainingTime = remainingTime,
                )

            val state = DownloadState.Downloading(progress)
            onStateUpdate(state)

            lastUpdateTime = currentTime
            lastDownloadedBytes = downloadedBytes
        }
    }

    private fun calculateSpeed(
        bytes: Long,
        timeMillis: Long,
    ): Long = if (timeMillis > 0) (bytes * 1000 / timeMillis) else 0L

    private fun calculateRemainingTime(
        remainingBytes: Long,
        speed: Long,
    ): Long = if (speed > 0) remainingBytes / speed else 0L
}
