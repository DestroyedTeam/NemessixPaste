package com.crosspaste.app

import kotlinx.coroutines.delay

internal object MacWindowFocusStatus {

    const val VISIBLE: Int = 1
    const val KEY: Int = 1 shl 1
    const val APP_ACTIVE: Int = 1 shl 2

    private const val CONFIRMED: Int = VISIBLE or KEY or APP_ACTIVE

    fun isConfirmed(status: Int?): Boolean = status != null && status and CONFIRMED == CONFIRMED
}

internal data class MacWindowFocusAttempt(
    val readinessNanos: Long,
    val nativeRequestNanos: Long?,
    val nativeStatus: Int?,
    val failure: Throwable?,
) {
    val confirmed: Boolean
        get() = failure == null && MacWindowFocusStatus.isConfirmed(nativeStatus)
}

internal data class MacWindowFocusResult(
    val attempts: List<MacWindowFocusAttempt>,
    val retryDelayNanos: Long,
    val totalNanos: Long,
) {
    val focused: Boolean
        get() = attempts.lastOrNull()?.confirmed == true
}

/**
 * Coordinates the two bounded native focus attempts used by the macOS recall shelf.
 *
 * A Compose [androidx.compose.ui.window.Window] may publish `visible=true` before its
 * AWT peer has a usable NSWindow. The first stage therefore waits briefly for the
 * already-owned Compose window to expose a displayable native target. It does not
 * require `isShowing`: repairing the state=show/native-hidden race is the purpose
 * of the AppKit call. A failed native confirmation gets exactly one retry; there is deliberately no
 * unbounded polling loop that could hold up a hotkey coroutine.
 */
internal class MacWindowFocusCoordinator(
    private val firstReadyTimeoutMillis: Long = 120L,
    private val retryReadyTimeoutMillis: Long = 80L,
    private val readyPollMillis: Long = 8L,
    private val retryDelayMillis: Long = 32L,
    private val sleep: suspend (Long) -> Unit = { delay(it) },
    private val nanoTime: () -> Long = System::nanoTime,
) {

    init {
        require(firstReadyTimeoutMillis >= 0L)
        require(retryReadyTimeoutMillis >= 0L)
        require(readyPollMillis > 0L)
        require(retryDelayMillis >= 0L)
    }

    suspend fun <T : Any> focus(
        acquireReadyTarget: () -> T?,
        requestNativeFocus: (T) -> Int,
    ): MacWindowFocusResult {
        val totalStartedAt = nanoTime()
        val attempts = ArrayList<MacWindowFocusAttempt>(2)

        attempts +=
            performAttempt(
                readyTimeoutMillis = firstReadyTimeoutMillis,
                acquireReadyTarget = acquireReadyTarget,
                requestNativeFocus = requestNativeFocus,
            )

        if (attempts.last().confirmed) {
            return MacWindowFocusResult(
                attempts = attempts.toList(),
                retryDelayNanos = 0L,
                totalNanos = elapsedSince(totalStartedAt),
            )
        }

        val retryDelayStartedAt = nanoTime()
        sleep(retryDelayMillis)
        val retryDelayNanos = elapsedSince(retryDelayStartedAt)

        attempts +=
            performAttempt(
                readyTimeoutMillis = retryReadyTimeoutMillis,
                acquireReadyTarget = acquireReadyTarget,
                requestNativeFocus = requestNativeFocus,
            )

        return MacWindowFocusResult(
            attempts = attempts.toList(),
            retryDelayNanos = retryDelayNanos,
            totalNanos = elapsedSince(totalStartedAt),
        )
    }

    private suspend fun <T : Any> performAttempt(
        readyTimeoutMillis: Long,
        acquireReadyTarget: () -> T?,
        requestNativeFocus: (T) -> Int,
    ): MacWindowFocusAttempt {
        val readinessStartedAt = nanoTime()
        val target = awaitReadyTarget(readyTimeoutMillis, acquireReadyTarget)
        val readinessNanos = elapsedSince(readinessStartedAt)

        if (target == null) {
            return MacWindowFocusAttempt(
                readinessNanos = readinessNanos,
                nativeRequestNanos = null,
                nativeStatus = null,
                failure = null,
            )
        }

        val nativeStartedAt = nanoTime()
        return runCatching { requestNativeFocus(target) }
            .fold(
                onSuccess = { status ->
                    MacWindowFocusAttempt(
                        readinessNanos = readinessNanos,
                        nativeRequestNanos = elapsedSince(nativeStartedAt),
                        nativeStatus = status,
                        failure = null,
                    )
                },
                onFailure = { error ->
                    MacWindowFocusAttempt(
                        readinessNanos = readinessNanos,
                        nativeRequestNanos = elapsedSince(nativeStartedAt),
                        nativeStatus = null,
                        failure = error,
                    )
                },
            )
    }

    private suspend fun <T : Any> awaitReadyTarget(
        timeoutMillis: Long,
        acquireReadyTarget: () -> T?,
    ): T? {
        val startedAt = nanoTime()
        val timeoutNanos = timeoutMillis * NANOS_PER_MILLISECOND

        while (true) {
            acquireReadyTarget()?.let { return it }
            if (elapsedSince(startedAt) >= timeoutNanos) {
                return null
            }
            sleep(readyPollMillis)
        }
    }

    private fun elapsedSince(startedAt: Long): Long = (nanoTime() - startedAt).coerceAtLeast(0L)

    private companion object {
        const val NANOS_PER_MILLISECOND: Long = 1_000_000L
    }
}
