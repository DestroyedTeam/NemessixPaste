package com.destroyedteam.nemessixpaste.app

import com.destroyedteam.nemessixpaste.utils.ioDispatcher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

internal object MacWindowFocusGenerationSource {
    private val allocatedGeneration = AtomicLong(0L)
    private val publicationLock = Any()
    private var requestedGeneration: Long = 0L
    private var committedGeneration: Long = 0L

    fun next(): Long = allocatedGeneration.incrementAndGet().also { check(it > 0L) }

    /**
     * Publishes recall intent before the caller can suspend behind clipboard publication. This is
     * the early tombstone for the previous generation: an A paste that is already inside a slow
     * system-clipboard write may finish that write, but every post-write restore/injection guard
     * observes B immediately and fails closed.
     */
    fun request(generation: Long): Boolean =
        synchronized(publicationLock) {
            require(generation > 0L)
            if (generation < requestedGeneration) {
                false
            } else {
                requestedGeneration = generation
                true
            }
        }

    fun commit(generation: Long): Boolean =
        synchronized(publicationLock) {
            require(generation > 0L)
            if (generation < requestedGeneration || generation < committedGeneration) {
                false
            } else {
                requestedGeneration = generation
                committedGeneration = generation
                true
            }
        }

    fun isLatestRequest(generation: Long): Boolean =
        synchronized(publicationLock) {
            generation > 0L && requestedGeneration == generation
        }

    fun current(): Long = synchronized(publicationLock) { committedGeneration }
}

internal object MacWindowFocusStatus {

    const val VISIBLE: Int = 1
    const val KEY: Int = 1 shl 1
    const val APP_ACTIVE: Int = 1 shl 2
    const val CANCELLED: Int = 1 shl 3

    private const val CONFIRMED: Int = VISIBLE or KEY or APP_ACTIVE

    fun isConfirmed(status: Int?): Boolean =
        status != null && status and CANCELLED == 0 && status and CONFIRMED == CONFIRMED
}

internal data class MacWindowFocusAttempt(
    val readinessNanos: Long,
    val nativeRequestNanos: Long?,
    val nativeStatus: Int?,
    val failure: Throwable?,
) {
    val confirmed: Boolean
        get() = failure == null && MacWindowFocusStatus.isConfirmed(nativeStatus)

    val cancelled: Boolean
        get() = nativeStatus == MacWindowFocusStatus.CANCELLED
}

internal class MacWindowFocusRequestTimeoutException(
    val timeoutMillis: Long,
) : RuntimeException(
        "macOS native focus request exceeded ${timeoutMillis}ms",
        null,
        false,
        false,
    )

internal enum class MacWindowFocusCompletion {
    NATIVE_CONFIRMED,
    WINDOW_FOCUS_SIGNAL,
    CANCELLED,
    EXHAUSTED,
}

internal data class MacWindowFocusResult(
    val generation: Long,
    val attempts: List<MacWindowFocusAttempt>,
    val retryDelayNanos: Long,
    val totalNanos: Long,
    val completion: MacWindowFocusCompletion,
) {
    val focused: Boolean
        get() =
            completion == MacWindowFocusCompletion.NATIVE_CONFIRMED ||
                completion == MacWindowFocusCompletion.WINDOW_FOCUS_SIGNAL
}

/**
 * Coordinates the bounded native focus requests used by the macOS recall shelf.
 *
 * Window readiness is sampled by the caller on the AWT event-dispatch thread. Native AppKit work
 * is always launched on [nativeRequestDispatcher], because `bringWindowToFront` synchronously waits
 * for the AppKit main queue and must never pin AWT/Compose while that queue is busy.
 *
 * Every interactive recall owns a generation. The AWT `windowGainedFocus` callback completes that
 * generation immediately, so an already-focused window never waits for or starts the fallback
 * request. Replacing or cancelling a generation also prevents a late native result from scheduling
 * another request for a hidden or newer shelf session.
 */
internal class MacWindowFocusCoordinator(
    private val firstReadyTimeoutMillis: Long = 120L,
    private val retryReadyTimeoutMillis: Long = 80L,
    private val readyPollMillis: Long = 8L,
    private val retryDelayMillis: Long = 32L,
    private val nativeAttemptTimeoutMillis: Long = 250L,
    private val sleep: suspend (Long) -> Unit = { delay(it) },
    private val nanoTime: () -> Long = System::nanoTime,
    nativeRequestDispatcher: CoroutineDispatcher = ioDispatcher,
) {

    private val activeSession = AtomicReference<FocusSession?>()
    private val nativeRequestScope = CoroutineScope(SupervisorJob() + nativeRequestDispatcher)

    init {
        require(firstReadyTimeoutMillis >= 0L)
        require(retryReadyTimeoutMillis >= 0L)
        require(readyPollMillis > 0L)
        require(retryDelayMillis >= 0L)
        require(nativeAttemptTimeoutMillis > 0L)
    }

    /** Activates [generation] without resetting an already-active generation's focus signal. */
    fun activateSession(generation: Long) {
        require(generation > 0L)
        while (true) {
            val current = activeSession.get()
            if (current?.generation == generation) return

            val next = FocusSession(generation)
            if (activeSession.compareAndSet(current, next)) {
                current?.cancelled?.complete(Unit)
                return
            }
        }
    }

    /** Cancels only the matching generation; a stale owner cannot cancel a newer recall. */
    fun cancelSession(generation: Long): Boolean {
        if (generation <= 0L) return false
        while (true) {
            val current = activeSession.get() ?: return false
            if (current.generation != generation) return false
            if (activeSession.compareAndSet(current, null)) {
                current.cancelled.complete(Unit)
                return true
            }
        }
    }

    fun cancelCurrentSession() {
        while (true) {
            val current = activeSession.get() ?: return
            if (activeSession.compareAndSet(current, null)) {
                current.cancelled.complete(Unit)
                return
            }
        }
    }

    /** Completes only the generation that currently owns the visible interactive shelf. */
    fun signalWindowFocused(generation: Long): Boolean {
        val current = activeSession.get() ?: return false
        if (generation <= 0L || current.generation != generation) return false
        return current.focused.complete(Unit) ||
            (activeSession.get() === current && current.focused.isCompleted)
    }

    fun currentGeneration(): Long = activeSession.get()?.generation ?: 0L

    suspend fun <T : Any> focus(
        generation: Long,
        acquireReadyTarget: () -> T?,
        canRequestNativeFocus: () -> Boolean = { true },
        requestNativeFocus: (T) -> Int,
    ): MacWindowFocusResult {
        val totalStartedAt = nanoTime()
        val attempts = ArrayList<MacWindowFocusAttempt>(2)
        val session =
            activeSession.get()?.takeIf { it.generation == generation }
                ?: return result(
                    generation = generation,
                    attempts = attempts,
                    retryDelayNanos = 0L,
                    totalStartedAt = totalStartedAt,
                    completion = MacWindowFocusCompletion.CANCELLED,
                )

        when (
            val first =
                performAttempt(
                    session = session,
                    readyTimeoutMillis = firstReadyTimeoutMillis,
                    acquireReadyTarget = acquireReadyTarget,
                    canRequestNativeFocus = canRequestNativeFocus,
                    requestNativeFocus = requestNativeFocus,
                )
        ) {
            AttemptResolution.Cancelled ->
                return result(
                    generation,
                    attempts,
                    retryDelayNanos = 0L,
                    totalStartedAt,
                    MacWindowFocusCompletion.CANCELLED,
                )
            AttemptResolution.FocusedByWindowSignal ->
                return result(
                    generation,
                    attempts,
                    retryDelayNanos = 0L,
                    totalStartedAt,
                    MacWindowFocusCompletion.WINDOW_FOCUS_SIGNAL,
                )
            is AttemptResolution.Completed -> attempts += first.attempt
        }

        if (attempts.last().cancelled) {
            cancelSession(generation)
            return result(
                generation,
                attempts,
                retryDelayNanos = 0L,
                totalStartedAt,
                MacWindowFocusCompletion.CANCELLED,
            )
        }

        if (attempts.last().confirmed && isCurrent(session)) {
            return result(
                generation,
                attempts,
                retryDelayNanos = 0L,
                totalStartedAt,
                MacWindowFocusCompletion.NATIVE_CONFIRMED,
            )
        }

        val retryDelayStartedAt = nanoTime()
        sleep(retryDelayMillis)
        val retryDelayNanos = elapsedSince(retryDelayStartedAt)

        completionBeforeRetry(session)?.let { completion ->
            return result(generation, attempts, retryDelayNanos, totalStartedAt, completion)
        }
        if (!canRequestNativeFocus()) {
            cancelSession(generation)
            return result(
                generation,
                attempts,
                retryDelayNanos,
                totalStartedAt,
                MacWindowFocusCompletion.CANCELLED,
            )
        }

        when (
            val retry =
                performAttempt(
                    session = session,
                    readyTimeoutMillis = retryReadyTimeoutMillis,
                    acquireReadyTarget = acquireReadyTarget,
                    canRequestNativeFocus = canRequestNativeFocus,
                    requestNativeFocus = requestNativeFocus,
                )
        ) {
            AttemptResolution.Cancelled ->
                return result(
                    generation,
                    attempts,
                    retryDelayNanos,
                    totalStartedAt,
                    MacWindowFocusCompletion.CANCELLED,
                )
            AttemptResolution.FocusedByWindowSignal ->
                return result(
                    generation,
                    attempts,
                    retryDelayNanos,
                    totalStartedAt,
                    MacWindowFocusCompletion.WINDOW_FOCUS_SIGNAL,
                )
            is AttemptResolution.Completed -> attempts += retry.attempt
        }

        if (attempts.last().cancelled) {
            cancelSession(generation)
            return result(
                generation,
                attempts,
                retryDelayNanos,
                totalStartedAt,
                MacWindowFocusCompletion.CANCELLED,
            )
        }

        val completion =
            when {
                !isCurrent(session) -> MacWindowFocusCompletion.CANCELLED
                session.focused.isCompleted -> MacWindowFocusCompletion.WINDOW_FOCUS_SIGNAL
                attempts.last().confirmed -> MacWindowFocusCompletion.NATIVE_CONFIRMED
                else -> MacWindowFocusCompletion.EXHAUSTED
            }
        return result(generation, attempts, retryDelayNanos, totalStartedAt, completion)
    }

    private suspend fun <T : Any> performAttempt(
        session: FocusSession,
        readyTimeoutMillis: Long,
        acquireReadyTarget: () -> T?,
        canRequestNativeFocus: () -> Boolean,
        requestNativeFocus: (T) -> Int,
    ): AttemptResolution {
        val readinessStartedAt = nanoTime()
        val target = awaitReadyTarget(session, readyTimeoutMillis, acquireReadyTarget)
        val readinessNanos = elapsedSince(readinessStartedAt)

        completionBeforeRetry(session)?.let { completion ->
            return completion.toAttemptResolution()
        }
        if (!canRequestNativeFocus()) {
            cancelSession(session.generation)
            return AttemptResolution.Cancelled
        }
        if (target == null) {
            return AttemptResolution.Completed(
                MacWindowFocusAttempt(
                    readinessNanos = readinessNanos,
                    nativeRequestNanos = null,
                    nativeStatus = null,
                    failure = null,
                ),
            )
        }
        val nativeStartedAt = nanoTime()
        val nativeResult = CompletableDeferred<MacWindowFocusAttempt>()
        val nativeJob =
            nativeRequestScope.launch {
                if (!isCurrent(session) || session.focused.isCompleted) return@launch
                if (!canRequestNativeFocus()) {
                    cancelSession(session.generation)
                    return@launch
                }
                val attempt =
                    runCatching { requestNativeFocus(target) }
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
                nativeResult.complete(attempt)
            }

        val resolution =
            try {
                withTimeoutOrNull(nativeAttemptTimeoutMillis) {
                    select<AttemptResolution> {
                        nativeResult.onAwait { attempt -> AttemptResolution.Completed(attempt) }
                        session.focused.onAwait { AttemptResolution.FocusedByWindowSignal }
                        session.cancelled.onAwait { AttemptResolution.Cancelled }
                    }
                } ?: AttemptResolution.Completed(
                    MacWindowFocusAttempt(
                        readinessNanos = readinessNanos,
                        nativeRequestNanos = elapsedSince(nativeStartedAt),
                        nativeStatus = null,
                        failure = MacWindowFocusRequestTimeoutException(nativeAttemptTimeoutMillis),
                    ),
                )
            } catch (error: CancellationException) {
                nativeJob.cancel()
                throw error
            }

        if (
            resolution !is AttemptResolution.Completed ||
            resolution.attempt.failure is MacWindowFocusRequestTimeoutException
        ) {
            // A blocking JNA call is not interruptible once AppKit has accepted it, but cancelling
            // the detached job prevents work that has not started and discards every late result.
            nativeJob.cancel()
        }

        return when {
            !isCurrent(session) -> AttemptResolution.Cancelled
            session.focused.isCompleted -> AttemptResolution.FocusedByWindowSignal
            else -> resolution
        }
    }

    private suspend fun <T : Any> awaitReadyTarget(
        session: FocusSession,
        timeoutMillis: Long,
        acquireReadyTarget: () -> T?,
    ): T? {
        val startedAt = nanoTime()
        val timeoutNanos = timeoutMillis * NANOS_PER_MILLISECOND

        while (true) {
            if (!isCurrent(session) || session.focused.isCompleted) return null
            acquireReadyTarget()?.let { return it }
            if (elapsedSince(startedAt) >= timeoutNanos) return null
            sleep(readyPollMillis)
        }
    }

    private fun completionBeforeRetry(session: FocusSession): MacWindowFocusCompletion? =
        when {
            !isCurrent(session) -> MacWindowFocusCompletion.CANCELLED
            session.focused.isCompleted -> MacWindowFocusCompletion.WINDOW_FOCUS_SIGNAL
            else -> null
        }

    private fun MacWindowFocusCompletion.toAttemptResolution(): AttemptResolution =
        when (this) {
            MacWindowFocusCompletion.WINDOW_FOCUS_SIGNAL -> AttemptResolution.FocusedByWindowSignal
            else -> AttemptResolution.Cancelled
        }

    private fun isCurrent(session: FocusSession): Boolean =
        activeSession.get() === session && !session.cancelled.isCompleted

    private fun result(
        generation: Long,
        attempts: List<MacWindowFocusAttempt>,
        retryDelayNanos: Long,
        totalStartedAt: Long,
        completion: MacWindowFocusCompletion,
    ): MacWindowFocusResult =
        MacWindowFocusResult(
            generation = generation,
            attempts = attempts.toList(),
            retryDelayNanos = retryDelayNanos,
            totalNanos = elapsedSince(totalStartedAt),
            completion = completion,
        )

    private fun elapsedSince(startedAt: Long): Long = (nanoTime() - startedAt).coerceAtLeast(0L)

    private data class FocusSession(
        val generation: Long,
        val focused: CompletableDeferred<Unit> = CompletableDeferred(),
        val cancelled: CompletableDeferred<Unit> = CompletableDeferred(),
    )

    private sealed interface AttemptResolution {
        data class Completed(
            val attempt: MacWindowFocusAttempt,
        ) : AttemptResolution

        data object FocusedByWindowSignal : AttemptResolution

        data object Cancelled : AttemptResolution
    }

    private companion object {
        const val NANOS_PER_MILLISECOND: Long = 1_000_000L
    }
}
