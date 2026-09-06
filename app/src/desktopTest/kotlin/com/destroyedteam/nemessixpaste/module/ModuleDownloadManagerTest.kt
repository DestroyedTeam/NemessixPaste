package com.destroyedteam.nemessixpaste.module

import com.destroyedteam.nemessixpaste.net.DownloadProgressListener
import com.destroyedteam.nemessixpaste.net.ResourcesClient
import io.ktor.http.HttpStatusCode
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okio.Path.Companion.toOkioPath
import java.nio.file.Files
import kotlin.coroutines.cancellation.CancellationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertSame

@OptIn(ExperimentalCoroutinesApi::class)
class ModuleDownloadManagerTest {
    private fun task(id: String = "zh") =
        DownloadTask(
            id = id,
            url = "https://example.test/$id.traineddata",
            fileName = "$id.traineddata",
            savePath = Files.createTempDirectory("nemessix-download-test").toOkioPath(),
            moduleId = "OCR",
        )

    private fun modules() =
        ModuleManager(
            mapOf(
                "OCR" to
                    mockk<ServiceModule> {
                        every { getModuleInitDownloadState() } returns ModuleDownloadState("OCR", 2, 0, emptyMap())
                        every { getFilePath(any()) } returns null
                    },
            ),
        )

    @Test
    fun `request channel cancellation is a retryable failure not user cancellation`() =
        runTest {
            val timeout = CancellationException("Request is timed out")
            val resources = mockk<ResourcesClient>()
            coEvery { resources.download(any(), any(), any()) } coAnswers {
                thirdArg<DownloadProgressListener>().onFailure(HttpStatusCode.OK, timeout)
            }
            val manager = ModuleDownloadManager(modules(), resources, backgroundScope)
            manager.downloadFile(task())
            runCurrent()
            val state = assertIs<DownloadState.Failed>(manager.getModuleDownloadState("OCR").value.fileStates["zh"])
            assertSame(timeout, state.error)
        }

    @Test
    fun `exception before receiving headers is a visible failure`() =
        runTest {
            val resources = mockk<ResourcesClient>()
            coEvery { resources.download(any(), any(), any()) } throws CancellationException("Request is timed out")
            val manager = ModuleDownloadManager(modules(), resources, backgroundScope)
            manager.downloadFile(task())
            runCurrent()
            assertIs<DownloadState.Failed>(manager.getModuleDownloadState("OCR").value.fileStates["zh"])
        }

    @Test
    fun `cancel then retry ignores old callbacks and old completion cleanup`() =
        runTest {
            val listeners = mutableListOf<DownloadProgressListener>()
            val finishRetry = CompletableDeferred<Unit>()
            val resources = mockk<ResourcesClient>()
            coEvery { resources.download(any(), any(), any()) } coAnswers {
                val listener = thirdArg<DownloadProgressListener>()
                listeners += listener
                if (listeners.size == 1) {
                    try {
                        awaitCancellation()
                    } finally {
                        listener.onFailure(HttpStatusCode.OK, CancellationException("old attempt"))
                    }
                } else {
                    finishRetry.await()
                    listener.onSuccess()
                }
            }
            val manager = ModuleDownloadManager(modules(), resources, backgroundScope)
            val task = task()
            manager.downloadFile(task)
            runCurrent()
            manager.cancelDownload(task.id)
            assertIs<DownloadState.Cancelled>(manager.getModuleDownloadState("OCR").value.fileStates[task.id])
            manager.downloadFile(task)
            runCurrent()
            listeners.first().onSuccess()
            assertIs<DownloadState.Downloading>(manager.getModuleDownloadState("OCR").value.fileStates[task.id])
            finishRetry.complete(Unit)
            runCurrent()
            assertIs<DownloadState.Completed>(manager.getModuleDownloadState("OCR").value.fileStates[task.id])
            manager.cancelDownload(task.id)
            assertIs<DownloadState.Completed>(manager.getModuleDownloadState("OCR").value.fileStates[task.id])
        }

    @Test
    fun `parallel languages retain independent completion states without prior UI subscription`() =
        runTest {
            val resources = mockk<ResourcesClient>()
            coEvery { resources.download(any(), any(), any()) } coAnswers {
                thirdArg<DownloadProgressListener>().onSuccess()
            }
            val manager = ModuleDownloadManager(modules(), resources, backgroundScope)
            manager.downloadFile(task("zh"))
            manager.downloadFile(task("en"))
            runCurrent()
            assertEquals(2, manager.getModuleDownloadState("OCR").value.completedFiles)
        }

    @Test
    fun `repeated download click does not start two writers`() =
        runTest {
            var requests = 0
            val resources = mockk<ResourcesClient>()
            coEvery { resources.download(any(), any(), any()) } coAnswers {
                requests++
                awaitCancellation()
            }
            val manager = ModuleDownloadManager(modules(), resources, backgroundScope)
            val task = task()
            manager.downloadFile(task)
            manager.downloadFile(task)
            runCurrent()
            assertEquals(1, requests)
        }
}
