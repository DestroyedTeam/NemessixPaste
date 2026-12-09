package com.destroyedteam.nemessixpaste.paste

import com.destroyedteam.nemessixpaste.app.MacAppWindowManager
import com.destroyedteam.nemessixpaste.app.MacSearchPasteSession
import com.destroyedteam.nemessixpaste.ui.model.PasteSearchState
import com.destroyedteam.nemessixpaste.ui.model.PasteSearchViewModel
import com.destroyedteam.nemessixpaste.ui.model.SearchRequestFingerprint
import com.destroyedteam.nemessixpaste.ui.paste.side.preview.MacShelfContentSummary
import com.destroyedteam.nemessixpaste.ui.paste.side.preview.SidePreviewCaches
import com.destroyedteam.nemessixpaste.ui.paste.side.preview.summarizeMacShelfContent
import com.destroyedteam.nemessixpaste.utils.ioDispatcher
import com.destroyedteam.nemessixpaste.utils.namedScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.awt.EventQueue
import java.awt.Window
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** Future producer seam. A name, title or AX role must NEVER be turned into capability evidence. */
fun interface MacShelfReceiverCapabilityProvider {
    fun currentCapabilities(session: MacSearchPasteSession): ReceiverPasteCapabilities?
}

/** There is currently no production capability producer; ordinary paste always keeps its payload. */
object UnknownMacShelfReceiverCapabilities : MacShelfReceiverCapabilityProvider {
    override fun currentCapabilities(session: MacSearchPasteSession): ReceiverPasteCapabilities? = null
}

internal data class MacShelfDecisionInput(
    val session: MacSearchPasteSession,
    val entry: PasteData,
    val entryIndex: Int,
    val query: SearchRequestFingerprint,
    val selection: List<Int>,
)

internal interface MacShelfDecisionHost {
    fun currentSession(): MacSearchPasteSession?

    fun snapshot(
        data: PasteData,
        session: MacSearchPasteSession,
    ): MacShelfDecisionInput?

    fun isCurrent(input: MacShelfDecisionInput): Boolean

    fun beginDecision(
        requestId: Long,
        session: MacSearchPasteSession,
    ): Boolean

    fun endDecision(
        requestId: Long,
        session: MacSearchPasteSession,
    )

    fun ownsDecision(
        requestId: Long,
        session: MacSearchPasteSession,
    ): Boolean

    fun createPlainAction(payload: () -> PasteData?): suspend () -> Unit
}

internal enum class MacShelfChoiceReason {
    EXPLICIT_PLAIN,
    VERIFIED_RISK,
    NO_PLAIN,
    NO_COMPATIBLE,
    PREPARATION_FAILED,
    STALE_TARGET,
}

internal data class MacShelfPasteChoiceState(
    val requestId: Long,
    val entryId: Long,
    val session: MacSearchPasteSession,
    val reason: MacShelfChoiceReason,
    val canConfirm: Boolean,
    val summary: MacShelfContentSummary?,
    val committing: Boolean = false,
    val receiverIsPlainOnly: Boolean = true,
)

internal data class MacShelfPreparedChoice(
    val plain: PasteData?,
    val summary: MacShelfContentSummary?,
    val assessment: PasteCompatibilityAssessment?,
    val preparationFailed: Boolean = false,
)

internal fun createPlainSearchPasteAction(
    payload: () -> PasteData?,
    registerSearchAction: (
        pasteDataProvider: () -> PasteData?,
        preparePaste: suspend (Int, PasteboardCommit) -> Boolean,
        onInteropDelivered: suspend (PasteData) -> Unit,
    ) -> (suspend () -> Unit),
    writePlain: suspend (PasteData, PasteboardCommit) -> Boolean,
    updateRecency: suspend (PasteData) -> Unit,
): suspend () -> Unit {
    val resolved = AtomicBoolean(false)
    val resolvedPlain = AtomicReference<PasteData?>(null)
    val resolveLock = Any()

    fun resolvePlain(): PasteData? =
        synchronized(resolveLock) {
            if (resolved.compareAndSet(false, true)) {
                resolvedPlain.set(payload()?.asPlainTextPaste())
            }
            resolvedPlain.get()
        }

    return registerSearchAction(
        { resolvePlain() },
        { _, commit -> resolvePlain()?.let { writePlain(it, commit) } == true },
        updateRecency,
    )
}

/** One request owns one bounded result, never a second global metadata or payload cache. */
internal suspend fun prepareMacShelfChoice(
    data: PasteData,
    session: MacSearchPasteSession,
    receiver: ReceiverPasteCapabilities?,
    explicitPlain: Boolean,
): MacShelfPreparedChoice =
    SidePreviewCaches.withMacShelfPreparation {
        val context = currentCoroutineContext()
        context.ensureActive()
        val summary = summarizeMacShelfContent(data) { context.ensureActive() }
        // Never let the shared legacy count projection bypass our bounded Mac metadata adapter.
        // This is a preparation limit, NOT a claim about receiver support or absent plain text.
        if (!explicitPlain && summary.metadataWasTruncated) {
            return@withMacShelfPreparation MacShelfPreparedChoice(null, summary, null, preparationFailed = true)
        }
        // Shared assessment and the writer retain exactly the same conversion, including whitespace.
        val plain by lazy(LazyThreadSafetyMode.NONE) { data.asPlainTextPaste() }
        val assessment =
            if (explicitPlain) null else data.assessPasteCompatibility(session.inputSession, receiver) { plain != null }
        context.ensureActive()
        if (assessment?.canSubmitOriginal == true) {
            MacShelfPreparedChoice(null, null, assessment)
        } else {
            val prepared = if (assessment?.status == PasteCompatibilityStatus.UNAVAILABLE) null else plain
            context.ensureActive()
            MacShelfPreparedChoice(prepared, summary, assessment)
        }
    }

/**
 * Mac-only, exact-session single-entry choice. Preparation/commit belong to this application scope,
 * not to a Popup rememberCoroutineScope; closing/hiding that Popup cannot cancel native-owned paste.
 */
class MacShelfPasteDecisionController internal constructor(
    private val runtimeTarget: String,
    private val host: MacShelfDecisionHost,
    private val receiverProvider: MacShelfReceiverCapabilityProvider = UnknownMacShelfReceiverCapabilities,
    private val scope: CoroutineScope = namedScope(ioDispatcher, "MacShelfPasteDecision"),
    private val prepare: suspend (
        PasteData,
        MacSearchPasteSession,
        ReceiverPasteCapabilities?,
        Boolean,
    ) -> MacShelfPreparedChoice = ::prepareMacShelfChoice,
) {
    private enum class Phase { PREPARING, CHOICE, COMMITTING }

    private class Request(
        val id: Long,
        val input: MacShelfDecisionInput,
        val receiver: ReceiverPasteCapabilities?,
        val explicit: Boolean,
        val original: suspend () -> Unit,
        val plain: AtomicReference<PasteData?>,
        val plainAction: suspend () -> Unit,
    ) {
        var phase = Phase.PREPARING
        var job: Job? = null
        var ownedPopup: Window? = null
        var popupListener: WindowAdapter? = null
        var onExternalLoss: (() -> Unit)? = null
        val finished = AtomicBoolean()
    }

    private val lock = Any()
    private var nextId = 0L
    private var pending: Request? = null
    private val _state = MutableStateFlow<MacShelfPasteChoiceState?>(null)
    internal val state: StateFlow<MacShelfPasteChoiceState?> = _state

    internal fun createPasteAction(
        data: PasteData,
        explicitPlain: Boolean = false,
        originalAction: suspend () -> Unit,
    ): suspend () -> Unit {
        if (runtimeTarget != "macos") return originalAction
        val session = host.currentSession()
        val receiver = session?.let(receiverProvider::currentCapabilities)
        // Critical fast path: NO assessment, plain export, contentSummary, metadata traversal or UI.
        if (!explicitPlain &&
            (
                receiver == null ||
                    receiver.inputSession != session?.inputSession ||
                    receiver.evidence == ReceiverCapabilityEvidence.UNKNOWN
            )
        ) {
            return originalAction
        }
        if (session == null) return {}
        val input = host.snapshot(data, session) ?: return {}
        val payload = AtomicReference<PasteData?>(null)
        val frozenPlainAction = host.createPlainAction(payload::get)
        val frozenReceiver = receiver?.copy(acceptedKinds = receiver.acceptedKinds.toSet())
        val submitted = AtomicBoolean()
        return {
            if (submitted.compareAndSet(false, true)) {
                revalidate()
                val request =
                    synchronized(lock) {
                        if (pending !=
                            null
                        ) {
                            null
                        } else {
                            Request(
                                ++nextId,
                                input,
                                frozenReceiver,
                                explicitPlain,
                                originalAction,
                                payload,
                                frozenPlainAction,
                            ).also {
                                pending =
                                    it
                            }
                        }
                    }
                if (request != null) {
                    val job = scope.launch(start = CoroutineStart.LAZY) { prepareRequest(request) }
                    synchronized(lock) { if (pending === request) request.job = job else job.cancel() }
                    job.start()
                }
            }
        }
    }

    private fun isCurrent(request: Request): Boolean =
        host.isCurrent(request.input) &&
            (request.explicit || receiverProvider.currentCapabilities(request.input.session) == request.receiver)

    private suspend fun prepareRequest(request: Request) {
        try {
            if (!isCurrent(request)) {
                finish(request)
                return
            }
            val result =
                try {
                    prepare(request.input.entry, request.input.session, request.receiver, request.explicit)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    MacShelfPreparedChoice(null, null, null, preparationFailed = true)
                }
            var direct = false
            synchronized(lock) {
                if (pending !== request || !isCurrent(request)) {
                    finish(request)
                    return
                }
                if (result.assessment?.canSubmitOriginal == true && !request.explicit) {
                    request.phase = Phase.COMMITTING
                    direct = true
                } else {
                    if (!host.beginDecision(request.id, request.input.session)) {
                        finish(request)
                        return
                    }
                    request.plain.set(result.plain)
                    request.phase = Phase.CHOICE
                    val reason =
                        when {
                            result.preparationFailed ||
                                result.assessment?.status == PasteCompatibilityStatus.UNAVAILABLE ->
                                MacShelfChoiceReason.PREPARATION_FAILED
                            result.plain == null -> MacShelfChoiceReason.NO_PLAIN
                            result.assessment?.status == PasteCompatibilityStatus.NO_COMPATIBLE_ALTERNATIVE ->
                                MacShelfChoiceReason.NO_COMPATIBLE
                            request.explicit -> MacShelfChoiceReason.EXPLICIT_PLAIN
                            else -> MacShelfChoiceReason.VERIFIED_RISK
                        }
                    _state.value =
                        MacShelfPasteChoiceState(
                            request.id,
                            request.input.entry.id,
                            request.input.session,
                            reason,
                            result.plain != null &&
                                reason in
                                setOf(
                                    MacShelfChoiceReason.EXPLICIT_PLAIN,
                                    MacShelfChoiceReason.VERIFIED_RISK,
                                ),
                            result.summary,
                            receiverIsPlainOnly = request.receiver?.acceptedKinds == setOf(PasteContentKind.TEXT),
                        )
                }
            }
            if (direct) {
                try {
                    if (isCurrent(request)) request.original()
                } finally {
                    finish(request)
                }
            }
        } catch (cancelled: CancellationException) {
            finish(request)
            throw cancelled
        }
    }

    internal fun confirm(requestId: Long) {
        val request =
            synchronized(lock) {
                val current = pending?.takeIf { it.id == requestId && it.phase == Phase.CHOICE } ?: return
                val state = _state.value?.takeIf { it.requestId == requestId && it.canConfirm } ?: return
                if (!host.isCurrent(current.input)) {
                    finish(current)
                    return
                }
                if (!isCurrent(current)) {
                    _state.value = state.copy(reason = MacShelfChoiceReason.STALE_TARGET, canConfirm = false)
                    return
                }
                current.phase = Phase.COMMITTING
                _state.value = state.copy(committing = true, canConfirm = false)
                current
            }
        // Keep the owned Popup alive until the frozen native action hides its shelf or finishes.
        val job =
            scope.launch(start = CoroutineStart.LAZY) {
                try {
                    if (isCurrent(request)) request.plainAction()
                } finally {
                    finish(request)
                }
            }
        synchronized(lock) { if (pending === request) request.job = job else job.cancel() }
        job.start()
    }

    internal fun cancel(requestId: Long): Boolean {
        val request =
            synchronized(lock) {
                val current = pending?.takeIf { it.id == requestId && it.phase != Phase.COMMITTING } ?: return false
                finish(current)
                current
            }
        request.job?.cancel()
        return true
    }

    /** Source cards can leave LazyRow while preparation is still pending, before any Popup exists. */
    internal fun cardDisposed(data: PasteData) {
        val requestId = synchronized(lock) { pending?.takeIf { it.input.entry === data }?.id }
        if (requestId != null) cancel(requestId)
    }

    internal fun revalidate() {
        val stale =
            synchronized(lock) {
                val request = pending ?: return
                if (request.phase == Phase.COMMITTING) {
                    // Our own hide has no positive session. A NEW positive recall is not exempt:
                    // retire old UI/request state and cancel the old job; native commit still owns its
                    // generation-guarded publication boundary and can never adopt the successor.
                    val session = host.currentSession()
                    request.takeIf { session != null && session != request.input.session }
                } else if (!host.isCurrent(request.input)) {
                    request
                } else {
                    if (!isCurrent(request)) {
                        _state.value =
                            _state.value?.copy(reason = MacShelfChoiceReason.STALE_TARGET, canConfirm = false)
                    }
                    null
                }
            }
        if (stale != null) {
            finish(stale)
            stale.job?.cancel()
        }
    }

    internal fun showsChoice(
        state: MacShelfPasteChoiceState,
        data: PasteData,
    ): Boolean =
        synchronized(lock) {
            pending?.let { it.id == state.requestId && it.input.entry === data && host.isCurrent(it.input) } == true
        }

    /** Registered by a request-keyed SwingPanel marker INSIDE our actual Compose Popup content. */
    internal fun registerOwnedPopup(
        requestId: Long,
        parent: Window,
        popup: Window,
    ) {
        val request =
            synchronized(lock) {
                pending?.takeIf {
                    it.id == requestId &&
                        it.phase != Phase.PREPARING &&
                        host.ownsDecision(it.id, it.input.session) &&
                        popup !== parent &&
                        popup.owner === parent &&
                        popup.type == Window.Type.POPUP &&
                        (it.ownedPopup == null || it.ownedPopup === popup)
                } ?: return
            }
        if (request.ownedPopup != null) return
        val listener =
            object : WindowAdapter() {
                override fun windowLostFocus(e: WindowEvent) {
                    if (e.oppositeWindow === parent) return
                    val passiveLoss = request.onExternalLoss
                    if (cancel(request.id)) passiveLoss?.invoke()
                }
            }
        synchronized(lock) {
            if (pending !== request) return
            request.ownedPopup = popup
            request.popupListener = listener
        }
        popup.addWindowFocusListener(listener)
    }

    /**
     * Never claim an arbitrary parent-owned POPUP. During mounting only, defer one AWT event turn
     * so the content marker can register its exact ancestor. If it did not, honor passive loss.
     */
    internal fun keepOwnedPopupFocus(
        generation: Long,
        parent: Window,
        opposite: Window?,
        onExternalLoss: () -> Unit,
    ): Boolean {
        val request =
            synchronized(lock) {
                pending
                    ?.takeIf {
                        it.phase != Phase.PREPARING &&
                            it.input.session.generation == generation &&
                            host.ownsDecision(it.id, it.input.session)
                    }?.also { it.onExternalLoss = onExternalLoss } ?: return false
            }
        val owned = request.ownedPopup
        if (owned != null) return opposite === owned
        EventQueue.invokeLater {
            val popup = request.ownedPopup
            val valid =
                synchronized(lock) {
                    pending === request &&
                        popup != null &&
                        popup.owner === parent &&
                        popup.isFocused &&
                        (opposite == null || opposite === popup) &&
                        host.ownsDecision(request.id, request.input.session)
                }
            if (!valid && cancel(request.id)) onExternalLoss()
        }
        return true
    }

    internal fun hasOwnedPopupFocus(generation: Long): Boolean =
        synchronized(lock) {
            pending?.let {
                it.input.session.generation == generation &&
                    host.ownsDecision(it.id, it.input.session) &&
                    it.ownedPopup?.isFocused == true
            } == true
        }

    private fun finish(request: Request) {
        if (!request.finished.compareAndSet(false, true)) return
        synchronized(lock) {
            if (pending === request) {
                pending = null
                _state.value = null
            }
            request.plain.set(null)
            host.endDecision(request.id, request.input.session)
        }
        val popup = request.ownedPopup
        val listener = request.popupListener
        request.ownedPopup = null
        request.popupListener = null
        request.onExternalLoss = null
        if (popup != null && listener != null) EventQueue.invokeLater { popup.removeWindowFocusListener(listener) }
    }

    internal fun close() {
        val current = synchronized(lock) { pending }
        if (current != null) {
            finish(current)
            current.job?.cancel()
        }
        scope.cancel()
    }
}

/** Production binding is installed only on Mac; the capability default is deliberately UNKNOWN. */
internal fun createMacShelfPasteDecisionController(
    manager: MacAppWindowManager,
    pasteboard: PasteboardService,
    search: PasteSearchViewModel,
    selection: () -> List<Int>,
    receiverProvider: MacShelfReceiverCapabilityProvider,
): MacShelfPasteDecisionController {
    val host =
        object : MacShelfDecisionHost {
            override fun currentSession() = manager.currentSearchPasteSession()

            override fun snapshot(
                data: PasteData,
                session: MacSearchPasteSession,
            ): MacShelfDecisionInput? {
                val results = search.searchResults.value
                val index = results.indexOfFirst { it === data }
                if (index < 0) return null
                return MacShelfDecisionInput(
                    session,
                    data,
                    index,
                    search.currentRequestFingerprint(),
                    selection().toList(),
                ).takeIf(::isCurrent)
            }

            override fun isCurrent(input: MacShelfDecisionInput): Boolean =
                currentSession() == input.session &&
                    search.searchResults.value.getOrNull(input.entryIndex) === input.entry &&
                    search.currentRequestFingerprint() == input.query &&
                    search.resolvedRequestFingerprint.value == input.query &&
                    selection() == input.selection &&
                    search.searchState.value in setOf(PasteSearchState.READY, PasteSearchState.LOADING_MORE)

            override fun beginDecision(
                requestId: Long,
                session: MacSearchPasteSession,
            ) = manager.beginSearchPasteDecision(requestId, session)

            override fun endDecision(
                requestId: Long,
                session: MacSearchPasteSession,
            ) = manager.endSearchPasteDecision(requestId, session)

            override fun ownsDecision(
                requestId: Long,
                session: MacSearchPasteSession,
            ) = manager.ownsSearchPasteDecision(requestId, session)

            override fun createPlainAction(payload: () -> PasteData?): suspend () -> Unit =
                createPlainSearchPasteAction(
                    payload = payload,
                    registerSearchAction = { pasteDataProvider, preparePaste, onInteropDelivered ->
                        manager.createSearchPasteActionWithInterop(
                            pasteDataProvider = pasteDataProvider,
                            preparePaste = preparePaste,
                            onInteropDelivered = onInteropDelivered,
                        )
                    },
                    writePlain = { plain, commit ->
                        pasteboard
                            .tryWritePasteboard(
                                pasteData = plain,
                                localOnly = true,
                                primary = true,
                                updateCreateTime = true,
                                commit = commit,
                            ).getOrNull() != null
                    },
                    updateRecency = { plain -> pasteboard.updatePasteRecency(plain) },
                )
        }
    return MacShelfPasteDecisionController("macos", host, receiverProvider)
}
