package com.destroyedteam.nemessixpaste.net

import com.destroyedteam.nemessixpaste.app.AppFileType
import com.destroyedteam.nemessixpaste.path.UserDataPathProvider
import com.destroyedteam.nemessixpaste.utils.getFileUtils
import io.github.oshai.kotlinlogging.KLogger
import io.ktor.client.HttpClient
import io.ktor.client.plugins.onDownload
import io.ktor.client.plugins.timeout
import io.ktor.client.request.prepareRequest
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.isSuccess
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okio.Path
import kotlin.coroutines.cancellation.CancellationException

abstract class AbstractResourcesClient(
    val userDataPathProvider: UserDataPathProvider,
) : ResourcesClient {

    companion object {
        val fileUtils = getFileUtils()

        // OCR traineddata is tens of MB. Keep connection/stall bounds without
        // applying the short metadata/URL-preview request deadline to its body.
        const val DOWNLOAD_REQUEST_TIMEOUT_MILLIS = 10 * 60 * 1000L
        const val DOWNLOAD_CONNECT_TIMEOUT_MILLIS = 15_000L
        const val DOWNLOAD_SOCKET_TIMEOUT_MILLIS = 60_000L
    }

    abstract val logger: KLogger

    abstract fun getHttpClient(): HttpClient

    private fun getTempFilePath(): Path =
        userDataPathProvider.resolve(
            fileName = fileUtils.createRandomFileName(),
            appFileType = AppFileType.TEMP,
        )

    override suspend fun download(
        url: String,
        path: Path,
        listener: DownloadProgressListener,
    ) {
        var shouldShowProgress = false
        getHttpClient()
            .prepareRequest(url) {
                timeout {
                    requestTimeoutMillis = DOWNLOAD_REQUEST_TIMEOUT_MILLIS
                    connectTimeoutMillis = DOWNLOAD_CONNECT_TIMEOUT_MILLIS
                    socketTimeoutMillis = DOWNLOAD_SOCKET_TIMEOUT_MILLIS
                }
                onDownload { bytesSent, contentLength ->
                    if (shouldShowProgress) {
                        listener.onProgress(bytesSent, contentLength)
                    }
                }
            }.execute { response ->
                if (response.status.isSuccess()) {
                    shouldShowProgress = true
                    val tempFilePath = getTempFilePath()
                    runCatching {
                        val channel = response.bodyAsChannel()
                        fileUtils.writeFile(tempFilePath, channel)
                        // A channel can already be closed-for-read when the final loop
                        // condition runs. Do not mistake its exceptional EOF for success.
                        channel.closedCause?.let { throw it }
                        currentCoroutineContext().ensureActive()
                        fileUtils.moveFile(tempFilePath, path).getOrThrow()
                    }.onSuccess {
                        listener.onSuccess()
                    }.onFailure { error ->
                        runCatching {
                            if (fileUtils.existFile(tempFilePath)) {
                                fileUtils.deleteFile(tempFilePath)
                            }
                        }.onFailure { e ->
                            logger.warn(e) { "Failed to delete temp file: $tempFilePath" }
                        }
                        // Only this attempt's temporary file is ours to remove. A
                        // failed replacement must preserve an already working model.
                        listener.onFailure(response.status, error)
                    }
                } else {
                    listener.onFailure(response.status, null)
                }
            }
    }

    override suspend fun request(url: String): Result<ClientResponse> =
        runCatching {
            val response = clientRequest(url, getHttpClient())
            if (response.status.isSuccess()) {
                ClientResponse(response)
            } else {
                logger.warn { "Failed to fetch data from $url, status code: ${response.status.value}" }
                throw kotlin.Exception("HTTP error: ${response.status.value}")
            }
        }.onFailure { e ->
            // Network/TLS failures (e.g. SunCertPathBuilderException behind a
            // TLS-intercepting proxy) must surface as Result.failure, not propagate:
            // callers rely on getOrNull()/onSuccess, and an escaping throw here would
            // crash the periodic update-check coroutine for the whole session.
            if (e is CancellationException) throw e
            logger.warn(e) { "Failed to request $url" }
        }

    abstract suspend fun clientRequest(
        url: String,
        client: HttpClient,
    ): HttpResponse
}
