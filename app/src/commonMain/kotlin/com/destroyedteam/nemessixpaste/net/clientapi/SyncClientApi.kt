package com.destroyedteam.nemessixpaste.net.clientapi

import com.destroyedteam.nemessixpaste.dto.secure.KeyExchangeRequest
import com.destroyedteam.nemessixpaste.dto.secure.KeyExchangeResponse
import com.destroyedteam.nemessixpaste.dto.secure.PairingRequest
import com.destroyedteam.nemessixpaste.dto.secure.TrustConfirmRequest
import com.destroyedteam.nemessixpaste.dto.secure.TrustConfirmResponse
import com.destroyedteam.nemessixpaste.dto.secure.TrustRequest
import com.destroyedteam.nemessixpaste.dto.secure.TrustResponse
import com.destroyedteam.nemessixpaste.dto.sync.AuthenticatedControlRequest
import com.destroyedteam.nemessixpaste.dto.sync.ControlChallenge
import com.destroyedteam.nemessixpaste.dto.sync.ControlOperation
import com.destroyedteam.nemessixpaste.dto.sync.SyncInfo
import com.destroyedteam.nemessixpaste.exception.StandardErrorCode
import com.destroyedteam.nemessixpaste.net.PasteClient
import com.destroyedteam.nemessixpaste.net.SyncApi
import com.destroyedteam.nemessixpaste.net.exception.ExceptionHandler
import com.destroyedteam.nemessixpaste.secure.SecureKeyPairSerializer
import com.destroyedteam.nemessixpaste.secure.SecureStore
import com.destroyedteam.nemessixpaste.utils.CryptographyUtils
import com.destroyedteam.nemessixpaste.utils.DateUtils.nowEpochMilliseconds
import com.destroyedteam.nemessixpaste.utils.HEADER_EXCHANGE_TIMESTAMP
import com.destroyedteam.nemessixpaste.utils.buildUrl
import io.github.oshai.kotlinlogging.KotlinLogging
import io.ktor.client.call.*
import io.ktor.client.statement.*
import io.ktor.http.*
import io.ktor.util.reflect.*

class SyncClientApi(
    private val pasteClient: PasteClient,
    private val exceptionHandler: ExceptionHandler,
    private val secureKeyPairSerializer: SecureKeyPairSerializer,
    private val secureStore: SecureStore,
    private val syncApi: SyncApi,
) {

    private val logger = KotlinLogging.logger {}

    suspend fun syncInfo(toUrl: URLBuilder.() -> Unit): ClientApiResult =
        request(logger, exceptionHandler, request = {
            pasteClient.get(urlBuilder = {
                toUrl()
                buildUrl("sync", "syncInfo")
            })
        }) { response ->
            response.body<SyncInfo>()
        }

    suspend fun heartbeat(
        syncInfo: SyncInfo? = null,
        targetAppInstanceId: String,
        toUrl: URLBuilder.() -> Unit,
    ): ClientApiResult =
        request(logger, exceptionHandler, request = {
            syncInfo?.let {
                pasteClient.post(
                    syncInfo,
                    typeInfo<SyncInfo>(),
                    headersBuilder = {
                        append("targetAppInstanceId", targetAppInstanceId)
                        append("secure", "1")
                    },
                    urlBuilder = {
                        toUrl()
                        buildUrl("sync", "heartbeat", "syncInfo")
                    },
                )
            } ?: run {
                pasteClient.get(
                    headersBuilder = {
                        append("targetAppInstanceId", targetAppInstanceId)
                    },
                    urlBuilder = {
                        toUrl()
                        buildUrl("sync", "heartbeat")
                    },
                )
            }
        }) {
            val result = it.bodyAsText()
            result.toIntOrNull()?.let { connectedVersion ->
                syncApi.compareVersion(connectedVersion)
            } ?: run {
                logger.warn { "heartbeat response is not a valid version int: '$result'" }
                null
            }
        }

    suspend fun trust(
        targetAppInstanceId: String,
        host: String,
        token: Int,
        toUrl: URLBuilder.() -> Unit,
    ): ClientApiResult =
        request(logger, exceptionHandler, request = {
            val signPublicKey = secureStore.secureKeyPair.getSignPublicKeyBytes(secureKeyPairSerializer)
            val cryptPublicKey = secureStore.secureKeyPair.getCryptPublicKeyBytes(secureKeyPairSerializer)
            val pairingRequest =
                PairingRequest(
                    signPublicKey,
                    cryptPublicKey,
                    token,
                    nowEpochMilliseconds(),
                )
            val sign =
                CryptographyUtils.signPairingRequest(
                    secureStore.secureKeyPair.signKeyPair.privateKey,
                    pairingRequest,
                )
            val trustRequest =
                TrustRequest(
                    pairingRequest,
                    sign,
                )
            pasteClient.post(
                trustRequest,
                typeInfo<TrustRequest>(),
                headersBuilder = {
                    append("nemessixpaste-host", host)
                },
                urlBuilder = {
                    toUrl()
                    buildUrl("sync", "trust")
                },
            )
        }) {
            val trustResponse = it.body<TrustResponse>()

            val receiveSignPublicKey =
                secureKeyPairSerializer.decodeSignPublicKey(
                    trustResponse.pairingResponse.signPublicKey,
                )
            val verifyResult =
                CryptographyUtils.verifyPairingResponse(
                    receiveSignPublicKey,
                    trustResponse.pairingResponse,
                    trustResponse.signature,
                )

            if (verifyResult) {
                secureStore.saveCryptPublicKey(targetAppInstanceId, trustResponse.pairingResponse.cryptPublicKey)
                true
            } else {
                logger.warn { "verifyResult is false" }
                false
            }
        }

    // [exchangeGeneration] is the caller-generated generation marker for this
    // exchange (see PendingExchangeLedger): it travels as the signed request
    // timestamp, the responder stores it with the pending entry, and a later
    // cancel echoes it so only this exact exchange can be released.
    suspend fun exchangeKeys(
        targetAppInstanceId: String,
        exchangeGeneration: Long,
        toUrl: URLBuilder.() -> Unit,
    ): ClientApiResult =
        request(logger, exceptionHandler, request = {
            val signPublicKey = secureStore.secureKeyPair.getSignPublicKeyBytes(secureKeyPairSerializer)
            val cryptPublicKey = secureStore.secureKeyPair.getCryptPublicKeyBytes(secureKeyPairSerializer)
            val timestamp = exchangeGeneration
            val signature =
                CryptographyUtils.signKeyExchangeRequest(
                    secureStore.secureKeyPair.signKeyPair.privateKey,
                    signPublicKey,
                    cryptPublicKey,
                    timestamp,
                )
            val request =
                KeyExchangeRequest(
                    signPublicKey = signPublicKey,
                    cryptPublicKey = cryptPublicKey,
                    timestamp = timestamp,
                    signature = signature,
                )
            pasteClient.post(
                request,
                typeInfo<KeyExchangeRequest>(),
                urlBuilder = {
                    toUrl()
                    buildUrl("sync", "trust", "v2", "exchange")
                },
            )
        }) {
            val response = it.body<KeyExchangeResponse>()

            val receiveSignPublicKey =
                secureKeyPairSerializer.decodeSignPublicKey(response.signPublicKey)
            val verifyResult =
                CryptographyUtils.verifyKeyExchangeResponse(
                    receiveSignPublicKey,
                    response,
                )

            if (verifyResult) {
                response
            } else {
                logger.warn { "exchangeKeys: signature verification failed" }
                null
            }
        }

    suspend fun trustV2Confirm(
        targetAppInstanceId: String,
        host: String,
        toUrl: URLBuilder.() -> Unit,
    ): ClientApiResult =
        request(logger, exceptionHandler, request = {
            val timestamp = nowEpochMilliseconds()
            val signature =
                CryptographyUtils.signTrustConfirm(
                    secureStore.secureKeyPair.signKeyPair.privateKey,
                    timestamp,
                )
            val request =
                TrustConfirmRequest(
                    timestamp = timestamp,
                    signature = signature,
                )
            pasteClient.post(
                request,
                typeInfo<TrustConfirmRequest>(),
                headersBuilder = {
                    append("nemessixpaste-host", host)
                },
                urlBuilder = {
                    toUrl()
                    buildUrl("sync", "trust", "v2", "confirm")
                },
            )
        }) {
            val response = it.body<TrustConfirmResponse>()
            // Save remote crypt public key is done in the server-side confirm handler
            // Here we just verify the response signature
            true
        }

    // Best-effort release of our pending v2 exchange on the responder (trust
    // dialog dismissed before confirm). The stored exchange owns one of the
    // responder's token-refresh counts, so without this the SAS overlay lingers
    // until closed manually (#4684). [exchangeGeneration] is the same marker we
    // sent with the exchange request: the responder only releases that exact
    // exchange, so a stale cancel cannot tear down a newer one. Idempotent
    // server-side; peers older than the route just fail and the caller ignores
    // the result.
    suspend fun trustV2Cancel(
        exchangeGeneration: Long,
        toUrl: URLBuilder.() -> Unit,
    ): ClientApiResult =
        request(logger, exceptionHandler, request = {
            pasteClient.post(
                "",
                typeInfo<String>(),
                headersBuilder = {
                    append(HEADER_EXCHANGE_TIMESTAMP, exchangeGeneration.toString())
                },
                urlBuilder = {
                    toUrl()
                    buildUrl("sync", "trust", "v2", "cancel")
                },
            )
        }) { true }

    suspend fun showToken(toUrl: URLBuilder.() -> Unit): ClientApiResult =
        request(logger, exceptionHandler, request = {
            pasteClient.get(urlBuilder = {
                toUrl()
                buildUrl("sync", "showToken")
            })
        }) { true }

    suspend fun showPairingCode(toUrl: URLBuilder.() -> Unit): ClientApiResult =
        request(logger, exceptionHandler, request = {
            pasteClient.get(urlBuilder = {
                toUrl()
                buildUrl("sync", "showPairingCode")
            })
        }) { true }

    suspend fun notifyExit(
        targetAppInstanceId: String,
        toUrl: URLBuilder.() -> Unit,
    ) {
        notifyControl(targetAppInstanceId, ControlOperation.NOTIFY_EXIT, "notifyExit", toUrl)
    }

    suspend fun notifyRemove(
        targetAppInstanceId: String,
        toUrl: URLBuilder.() -> Unit,
    ) {
        notifyControl(targetAppInstanceId, ControlOperation.NOTIFY_REMOVE, "notifyRemove", toUrl)
    }

    private suspend fun notifyControl(
        targetAppInstanceId: String,
        operation: ControlOperation,
        legacyPath: String,
        toUrl: URLBuilder.() -> Unit,
    ) {
        val challengeResult =
            request(logger, exceptionHandler, request = {
                pasteClient.get(
                    headersBuilder = {
                        append("targetAppInstanceId", targetAppInstanceId)
                    },
                    urlBuilder = {
                        toUrl()
                        buildUrl("sync", "control", "challenge")
                    },
                )
            }) { response ->
                response.body<ControlChallenge>()
            }
        if (challengeResult is SuccessResult) {
            val challenge = challengeResult.getResult<ControlChallenge>()
            request(logger, exceptionHandler, request = {
                pasteClient.post(
                    AuthenticatedControlRequest(
                        challengeId = challenge.id,
                        challengeNonce = challenge.nonce,
                        targetAppInstanceId = targetAppInstanceId,
                        operation = operation,
                    ),
                    typeInfo<AuthenticatedControlRequest>(),
                    headersBuilder = {
                        append("targetAppInstanceId", targetAppInstanceId)
                        append("secure", "1")
                    },
                    urlBuilder = {
                        toUrl()
                        buildUrl("sync", "control", legacyPath)
                    },
                )
            }) { true }
        } else if (
            challengeResult is FailureResult &&
            challengeResult.exception.match(StandardErrorCode.NOT_FOUND_API)
        ) {
            request(logger, exceptionHandler, request = {
                pasteClient.get(urlBuilder = {
                    toUrl()
                    buildUrl("sync", legacyPath)
                })
            }) { true }
        }
    }
}
