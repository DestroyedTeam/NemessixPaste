package com.destroyedteam.nemessixpaste.net.clientapi

import com.destroyedteam.nemessixpaste.config.CommonConfigManager
import com.destroyedteam.nemessixpaste.dto.pull.PullFileRequest
import com.destroyedteam.nemessixpaste.exception.StandardErrorCode
import com.destroyedteam.nemessixpaste.net.PasteClient
import com.destroyedteam.nemessixpaste.net.exception.ExceptionHandler
import com.destroyedteam.nemessixpaste.paste.PasteData
import com.destroyedteam.nemessixpaste.utils.buildUrl
import io.github.oshai.kotlinlogging.KotlinLogging
import io.ktor.client.call.*
import io.ktor.client.statement.*
import io.ktor.http.*
import io.ktor.util.reflect.*

class PullClientApi(
    private val pasteClient: PasteClient,
    private val configManager: CommonConfigManager,
    private val exceptionHandler: ExceptionHandler,
) {

    private val logger = KotlinLogging.logger {}

    suspend fun pullFile(
        pullFileRequest: PullFileRequest,
        targetAppInstanceId: String,
        toUrl: URLBuilder.() -> Unit,
    ): ClientApiResult =
        safeApiCall(logger, exceptionHandler) {
            val response =
                pasteClient.postWithTimeouts(
                    message = pullFileRequest,
                    messageType = typeInfo<PullFileRequest>(),
                    timeout = 30_000L,
                    connectTimeoutMillis = 800L,
                    socketTimeoutMillis = 15_000L,
                    headersBuilder = {
                        append("targetAppInstanceId", targetAppInstanceId)
                        if (configManager.getCurrentConfig().enableEncryptSync) {
                            append("secure", "1")
                        }
                    },
                    urlBuilder = {
                        toUrl()
                        buildUrl("pull", "file")
                    },
                )
            result(response, "file", pullFileRequest)
        }

    suspend fun pullIcon(
        source: String,
        targetAppInstanceId: String,
        toUrl: URLBuilder.() -> Unit,
    ): ClientApiResult =
        safeApiCall(logger, exceptionHandler) {
            val response =
                pasteClient.getWithTimeouts(
                    timeout = 5_000L,
                    connectTimeoutMillis = 800L,
                    socketTimeoutMillis = 5_000L,
                    headersBuilder = {
                        append("targetAppInstanceId", targetAppInstanceId)
                        if (configManager.getCurrentConfig().enableEncryptSync) {
                            append("secure", "1")
                        }
                    },
                    urlBuilder = {
                        toUrl()
                        buildUrl("pull", "icon", source)
                    },
                )
            result(response, "icon", response.request.url)
        }

    @Suppress("unused")
    suspend fun pullLatestPaste(
        targetAppInstanceId: String,
        toUrl: URLBuilder.() -> Unit,
    ): ClientApiResult =
        request(logger, exceptionHandler, request = {
            pasteClient.get(
                headersBuilder = {
                    append("targetAppInstanceId", targetAppInstanceId)
                    if (configManager.getCurrentConfig().enableEncryptSync) {
                        append("secure", "1")
                    }
                },
                urlBuilder = {
                    toUrl()
                    buildUrl("pull", "paste")
                },
            )
        }) { response ->
            response.body<PasteData>().copy(remote = true)
        }

    suspend fun pullPasteBatch(
        targetAppInstanceId: String,
        createTime: Long?,
        limit: Long,
        toUrl: URLBuilder.() -> Unit,
    ): ClientApiResult =
        request(logger, exceptionHandler, request = {
            pasteClient.get(
                headersBuilder = {
                    append("targetAppInstanceId", targetAppInstanceId)
                    if (configManager.getCurrentConfig().enableEncryptSync) {
                        append("secure", "1")
                    }
                },
                urlBuilder = {
                    toUrl()
                    buildUrl("pull", "pasteBatch")
                    if (createTime != null) {
                        parameters.append("createTime", createTime.toString())
                    }
                    parameters.append("limit", limit.toString())
                },
            )
        }) { response ->
            response.body<List<PasteData>>().map { it.copy(remote = true) }
        }

    private suspend fun result(
        response: HttpResponse,
        api: String,
        key: Any,
    ): ClientApiResult =
        if (response.status.value == 200) {
            logger.debug { "Success to pull $api" }
            SuccessResult(response.bodyAsChannel())
        } else {
            val errorCode =
                if (api == "file") {
                    StandardErrorCode.PULL_FILE_CHUNK_TASK_FAIL
                } else {
                    StandardErrorCode.PULL_ICON_TASK_FAIL
                }
            runCatching {
                val failResponse = response.body<FailResponse>()
                createFailureResult(
                    errorCode,
                    "Fail to pull $api $key: ${response.status.value} $failResponse",
                )
            }.getOrElse {
                createFailureResult(
                    errorCode,
                    "Fail to pull $api $key: ${response.status.value}",
                )
            }
        }
}
