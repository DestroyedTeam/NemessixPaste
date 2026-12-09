package com.destroyedteam.nemessixpaste.paste

import com.destroyedteam.nemessixpaste.app.MacSearchPasteSession
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createHtmlPasteItem
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createTextPasteItem
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createUrlPasteItem
import com.destroyedteam.nemessixpaste.ui.model.SearchRequestFingerprint
import com.destroyedteam.nemessixpaste.ui.paste.side.preview.MacShelfTestFixtures
import com.destroyedteam.nemessixpaste.utils.getJsonUtils
import io.mockk.every
import io.mockk.spyk
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MacShelfPasteDecisionControllerTest {
    @Suppress("unused")
    private val bootstrap = getJsonUtils()

    @Test
    fun `createPlainAction resolves a payload that was null at factory time lazily`() =
        runBlocking {
            val host = MacDecisionTestHost(mixed())
            var payload: PasteData? = null
            var reads = 0
            val action =
                host.createPlainAction {
                    reads++
                    payload
                }
            assertEquals(0, reads)
            payload = host.data
            action()
            assertEquals(1, reads)
            assertEquals(host.data, host.writes.single())
        }

    @Test
    fun `production plain action wiring resolves only at execution for prepare and interop`() =
        runBlocking {
            val host = MacDecisionTestHost(mixed())
            var reads = 0
            val writes = mutableListOf<PasteData>()
            var prepared = false
            lateinit var provider: () -> PasteData?
            lateinit var prepare: suspend (Int, PasteboardCommit) -> Boolean
            lateinit var onInteropDelivered: suspend (PasteData) -> Unit
            val action =
                createPlainSearchPasteAction(
                    payload = {
                        reads++
                        host.data
                    },
                    registerSearchAction = {
                        registeredProvider,
                        registeredPrepare,
                        registeredDelivered,
                        ->
                        provider = registeredProvider
                        prepare = registeredPrepare
                        onInteropDelivered = registeredDelivered
                        {
                            prepared = prepare(0, PasteboardCommit.IMMEDIATE)
                        }
                    },
                    writePlain = { plain, _ ->
                        writes += plain
                        true
                    },
                    updateRecency = { plain -> writes += plain },
                )
            assertEquals(0, reads)
            action()
            assertTrue(prepared)
            assertEquals(1, reads)
            assertEquals(host.data.asPlainTextPaste()!!.toStoredJson(), writes.single().toStoredJson())

            reads = 0
            writes.clear()
            val emulatorAction =
                createPlainSearchPasteAction(
                    payload = {
                        reads++
                        host.data
                    },
                    registerSearchAction = {
                        registeredProvider,
                        _,
                        registeredDelivered,
                        ->
                        provider = registeredProvider
                        onInteropDelivered = registeredDelivered
                        {
                            provider()?.let { onInteropDelivered(it) }
                        }
                    },
                    writePlain = { _, _ -> error("emulator path must not prepare") },
                    updateRecency = { plain -> writes += plain },
                )
            emulatorAction()
            assertEquals(1, reads)
            assertEquals(host.data.asPlainTextPaste()!!.toStoredJson(), writes.single().toStoredJson())

            writes.clear()
            val nullAction =
                createPlainSearchPasteAction(
                    payload = { null },
                    registerSearchAction = { _, registeredPrepare, _ ->
                        {
                            assertFalse(registeredPrepare(0, PasteboardCommit.IMMEDIATE))
                        }
                    },
                    writePlain = { plain, _ ->
                        writes += plain
                        true
                    },
                    updateRecency = { plain -> writes += plain },
                )
            nullAction()
            assertTrue(writes.isEmpty())
        }

    @Test
    fun `unknown stale receiver and non Mac paths return frozen original without any preparation`() =
        runBlocking {
            for (target in listOf("macos", "windows", "linux-generic")) {
                for (kind in listOf("unknown", "stale", "missing")) {
                    val host = MacDecisionTestHost(mixed())
                    host.receiver =
                        when (kind) {
                            "unknown" ->
                                ReceiverPasteCapabilities(
                                    host.session.inputSession,
                                    ReceiverCapabilityEvidence.UNKNOWN,
                                    emptySet(),
                                )
                            "stale" -> host.receiver!!.copy(inputSession = "old")
                            else -> null
                        }
                    var preparations = 0
                    val controller =
                        controller(host, target) { _, _, _, _ ->
                            preparations++
                            error("must not prepare")
                        }
                    var direct = 0
                    try {
                        val frozen: suspend () -> Unit = { direct++ }
                        val action = controller.createPasteAction(host.data, originalAction = frozen)
                        assertTrue(action === frozen)
                        action()
                        assertEquals(1, direct)
                        assertEquals(0, preparations)
                        assertEquals(0, host.snapshotCalls)
                        assertEquals(0, host.plainFactories)
                        assertNull(controller.state.value)
                    } finally {
                        controller.close()
                    }
                }
            }
        }

    @Test
    fun `known risk has safe cancel and exact stored payload never changes`() =
        runBlocking {
            val host = MacDecisionTestHost(mixed())
            val original = host.data.toStoredJson()
            val controller = controller(host)
            var originalCalls = 0
            try {
                controller.createPasteAction(host.data, originalAction = { originalCalls++ })()
                val choice = choice(controller)
                assertEquals(MacShelfChoiceReason.VERIFIED_RISK, choice.reason)
                assertTrue(choice.canConfirm)
                assertEquals(1, choice.summary!!.knownAttachmentCount)
                assertTrue(controller.cancel(choice.requestId))
                assertNull(controller.state.value)
                assertNull(host.owned)
                assertNull(host.payload?.invoke())
                assertEquals(0, originalCalls)
                assertEquals(0, host.writes.size)
                assertEquals(original, host.data.toStoredJson())
            } finally {
                controller.close()
            }
        }

    @Test
    fun `explicit plain works with unknown provider and confirms exact whitespace once`() =
        runBlocking {
            val host = MacDecisionTestHost(mixed())
            host.receiver = null
            val controller = controller(host)
            val raw = host.data.toStoredJson()
            try {
                val action =
                    controller.createPasteAction(
                        host.data,
                        explicitPlain = true,
                        originalAction = { error("no original") },
                    )
                action()
                action()
                val choice = choice(controller)
                assertEquals(MacShelfChoiceReason.EXPLICIT_PLAIN, choice.reason)
                controller.confirm(choice.requestId)
                controller.confirm(choice.requestId)
                waitFor { host.writes.size == 1 && controller.state.value == null }
                val plain = host.writes.single()
                assertEquals(
                    " \t exact\r\n ",
                    (plain.pasteAppearItem as com.destroyedteam.nemessixpaste.paste.item.PasteText).text,
                )
                assertEquals(0, plain.pasteCollection.pasteItems.size)
                assertEquals(PasteType.TEXT_TYPE.type, plain.pasteType)
                assertEquals(raw, host.data.toStoredJson())
                assertNull(host.payload?.invoke())
            } finally {
                controller.close()
            }
        }

    @Test
    fun `no plain no compatible and preparation failure disable confirmation without publishing`() =
        runBlocking {
            for (kind in listOf("no-plain", "no-compatible", "failed")) {
                val host =
                    MacDecisionTestHost(
                        if (kind ==
                            "no-plain"
                        ) {
                            MacShelfTestFixtures.history(MacShelfTestFixtures.image("x.png"))
                        } else {
                            mixed()
                        },
                    )
                if (kind ==
                    "no-compatible"
                ) {
                    host.receiver = host.receiver!!.copy(acceptedKinds = setOf(PasteContentKind.IMAGE))
                }
                val controller =
                    if (kind ==
                        "failed"
                    ) {
                        controller(host) { _, _, _, _ -> error("synthetic preparation failure") }
                    } else {
                        controller(host)
                    }
                try {
                    controller.createPasteAction(host.data, originalAction = { error("no original") })()
                    val choice = choice(controller)
                    assertEquals(
                        when (kind) {
                            "no-plain" -> MacShelfChoiceReason.NO_PLAIN
                            "no-compatible" -> MacShelfChoiceReason.NO_COMPATIBLE
                            else -> MacShelfChoiceReason.PREPARATION_FAILED
                        },
                        choice.reason,
                    )
                    assertFalse(choice.canConfirm)
                    controller.confirm(choice.requestId)
                    assertEquals(0, host.writes.size)
                    assertTrue(controller.cancel(choice.requestId))
                } finally {
                    controller.close()
                }
            }
        }

    @Test
    fun `real TEXT URL goes compatible direct but explicit LINK requires choice regardless title or id`() =
        runBlocking {
            for (link in listOf(false, true)) {
                val item =
                    if (link) {
                        createUrlPasteItem(
                            url = "https://example.test/",
                        )
                    } else {
                        createTextPasteItem(text = "https://example.test/")
                    }
                val host = MacDecisionTestHost(MacShelfTestFixtures.history(item))
                val controller = controller(host)
                var direct = 0
                try {
                    controller.createPasteAction(host.data, originalAction = { direct++ })()
                    if (link) {
                        assertEquals(MacShelfChoiceReason.VERIFIED_RISK, choice(controller).reason)
                        assertEquals(0, direct)
                    } else {
                        waitFor { direct == 1 }
                        assertNull(controller.state.value)
                    }
                } finally {
                    controller.close()
                }
            }
        }

    @Test
    fun `entry selection query presentation capture and generation changes leave no hidden pending`() =
        runBlocking {
            for (dimension in listOf(
                "entry",
                "selection",
                "query",
                "presentation",
                "capture",
                "generation",
                "position",
            )) {
                val host = MacDecisionTestHost(mixed())
                val controller = controller(host)
                try {
                    controller.createPasteAction(host.data, originalAction = { error("no original") })()
                    val choice = choice(controller)
                    when (dimension) {
                        "entry" -> host.data = host.data.copy(hash = "new-revision")
                        "selection" -> host.selection = listOf(0)
                        "query" -> host.query = host.query.copy(rawInput = "new query")
                        "presentation" -> host.session = host.session.copy(presentationId = 2)
                        "capture" -> host.session = host.session.copy(captureId = 2)
                        "generation" -> host.session = host.session.copy(generation = 2)
                        else -> host.entryIndex = 2
                    }
                    controller.confirm(choice.requestId)
                    assertNull(controller.state.value, dimension)
                    assertNull(host.owned, dimension)
                    assertNull(host.payload?.invoke(), dimension)
                    assertEquals(0, host.writes.size, dimension)
                } finally {
                    controller.close()
                }
            }
        }

    @Test
    fun `receiver evidence invalidation remains visible disabled on the same card then cancel clears its lease`() =
        runBlocking {
            val host = MacDecisionTestHost(mixed())
            val controller = controller(host)
            try {
                controller.createPasteAction(host.data, originalAction = { error("no original") })()
                val choice = choice(controller)
                host.receiver = null
                controller.confirm(choice.requestId)
                val stale = controller.state.value!!
                assertEquals(MacShelfChoiceReason.STALE_TARGET, stale.reason)
                assertFalse(stale.canConfirm)
                assertTrue(controller.showsChoice(stale, host.data))
                controller.revalidate()
                assertNotNull(controller.state.value)
                assertTrue(controller.cancel(choice.requestId))
                assertNull(host.owned)
                assertNull(host.payload?.invoke())
                assertEquals(0, host.writes.size)
            } finally {
                controller.close()
            }
        }

    @Test
    fun `new recall cancels old preparation and can immediately open its own choice`() =
        runBlocking {
            val host = MacDecisionTestHost(mixed())
            val began = CompletableDeferred<Unit>()
            val cancelled = CompletableDeferred<Unit>()
            val attempts = AtomicInteger()
            val controller =
                controller(host) { data, session, receiver, explicit ->
                    if (attempts.incrementAndGet() == 1) {
                        began.complete(Unit)
                        try {
                            CompletableDeferred<Unit>().await()
                        } finally {
                            cancelled.complete(Unit)
                        }
                    }
                    prepareMacShelfChoice(data, session, receiver, explicit)
                }
            try {
                controller.createPasteAction(host.data, explicitPlain = true, originalAction = {})()
                withTimeout(5000) { began.await() }
                host.session = host.session.copy(generation = 2, presentationId = 2)
                controller.revalidate()
                withTimeout(5000) { cancelled.await() }
                controller.createPasteAction(host.data, explicitPlain = true, originalAction = {})()
                assertEquals(2L, choice(controller).session.generation)
                assertEquals(0, host.writes.size)
            } finally {
                controller.close()
            }
        }

    @Test
    fun `own popup removal and parent hide do not cancel native owned commit but new recall does`() =
        runBlocking {
            for (recall in listOf(false, true)) {
                val host = MacDecisionTestHost(mixed())
                host.commitBarrier = CompletableDeferred()
                val controller = controller(host)
                try {
                    controller.createPasteAction(host.data, explicitPlain = true, originalAction = {})()
                    val first = choice(controller)
                    controller.confirm(first.requestId)
                    withTimeout(5000) { host.commitEntered.await() }
                    assertFalse(controller.cancel(first.requestId)) // Popup disposal is not transaction cancellation.
                    host.visible = false
                    controller.revalidate()
                    if (recall) {
                        host.session = host.session.copy(generation = 2, presentationId = 2)
                        host.visible = true
                        controller.revalidate()
                        controller.createPasteAction(host.data, explicitPlain = true, originalAction = {})()
                        assertEquals(2L, choice(controller).session.generation)
                        host.commitBarrier!!.complete(Unit)
                        assertEquals(0, host.writes.size)
                    } else {
                        host.commitBarrier!!.complete(Unit)
                        waitFor { host.writes.size == 1 && controller.state.value == null }
                    }
                } finally {
                    controller.close()
                }
            }
        }

    @Test
    fun `close explicitly clears completed choice payload state and owned guard`() =
        runBlocking {
            val host = MacDecisionTestHost(mixed())
            val controller = controller(host)
            controller.createPasteAction(host.data, explicitPlain = true, originalAction = {})()
            choice(controller)
            assertNotNull(host.payload?.invoke())
            controller.close()
            assertNull(host.payload?.invoke())
            assertNull(host.owned)
            assertNull(controller.state.value)
            assertEquals(0, host.writes.size)
        }

    @Test
    fun `non text only known risk retains honest evidence and the generic frozen operation copy`() =
        runBlocking {
            val host = MacDecisionTestHost(mixed())
            host.receiver = host.receiver!!.copy(acceptedKinds = setOf(PasteContentKind.TEXT, PasteContentKind.IMAGE))
            val controller = controller(host)
            try {
                controller.createPasteAction(host.data, originalAction = {})()
                val state = choice(controller)
                assertEquals(MacShelfChoiceReason.VERIFIED_RISK, state.reason)
                assertFalse(state.receiverIsPlainOnly)
            } finally {
                controller.close()
            }
        }

    @Test
    fun `offscreen card disposal cancels preparation before any popup exists`() =
        runBlocking {
            val host = MacDecisionTestHost(mixed())
            val began = CompletableDeferred<Unit>()
            val cancelled = CompletableDeferred<Unit>()
            val controller =
                controller(host) { _, _, _, _ ->
                    began.complete(Unit)
                    try {
                        CompletableDeferred<MacShelfPreparedChoice>().await()
                    } finally {
                        cancelled.complete(Unit)
                    }
                }
            try {
                controller.createPasteAction(host.data, explicitPlain = true, originalAction = {})()
                withTimeout(5000) { began.await() }
                controller.cardDisposed(host.data)
                withTimeout(5000) { cancelled.await() }
                assertNull(controller.state.value)
                assertNull(host.owned)
                assertNull(host.payload?.invoke())
                assertEquals(0, host.writes.size)
            } finally {
                controller.close()
            }
        }

    @Test
    fun `known risk budget stops before shared assessment or conversion scans huge path input`() =
        runBlocking {
            var reads = 0
            val paths =
                object : AbstractList<String>() {
                    override val size = Int.MAX_VALUE

                    override fun toString(): String = "<virtual bounded-path fixture>"

                    override fun hashCode(): Int = System.identityHashCode(this)

                    override fun equals(other: Any?): Boolean = other === this

                    override fun get(index: Int): String {
                        reads++
                        check(index < 100) { "unbounded path traversal" }
                        return "file$index.pdf"
                    }
                }
            val files = MacShelfTestFixtures.files("ignored.pdf").copy(relativePathList = paths)
            val data = spyk(MacShelfTestFixtures.history(files, createTextPasteItem(text = "unchanged")))
            every { data.getPasteAppearItems() } throws AssertionError("shared assessment/conversion must not run")
            assertEquals(0, reads, "Fixture spy diagnostics must remain O(1)")
            val session = MacSearchPasteSession(1, 1, 1)
            val receiver =
                ReceiverPasteCapabilities(
                    session.inputSession,
                    ReceiverCapabilityEvidence.USER_CONFIRMED,
                    setOf(PasteContentKind.TEXT),
                )
            val result = prepareMacShelfChoice(data, session, receiver, explicitPlain = false)
            assertTrue(result.preparationFailed)
            assertTrue(result.summary!!.metadataWasTruncated)
            assertNull(result.assessment)
            assertNull(result.plain)
            assertTrue(reads < 100)
            verify(exactly = 0) { data.getPasteAppearItems() }
            println(
                "PHASE2 bounded risk: pathReads=$reads, sharedAppearCalls=0, budget=${result.summary.metadataBudgetBytes}",
            )
        }

    private fun mixed() =
        MacShelfTestFixtures.history(
            createHtmlPasteItem(html = "<p>do not mutate</p>"),
            createTextPasteItem(text = " \t exact\r\n "),
            MacShelfTestFixtures.files("private/report.pdf"),
        )

    private fun controller(
        host: MacDecisionTestHost,
        target: String = "macos",
        prepare: suspend (
            PasteData,
            MacSearchPasteSession,
            ReceiverPasteCapabilities?,
            Boolean,
        ) -> MacShelfPreparedChoice = ::prepareMacShelfChoice,
    ) = MacShelfPasteDecisionController(
        target,
        host,
        MacShelfReceiverCapabilityProvider { host.receiver },
        CoroutineScope(
            SupervisorJob() + Dispatchers.Default,
        ),
        prepare,
    )

    private suspend fun choice(controller: MacShelfPasteDecisionController) =
        withTimeout(5000) {
            controller.state.filterNotNull().first()
        }

    private suspend fun waitFor(condition: () -> Boolean) {
        withTimeout(5000) { while (!condition()) delay(5) }
    }
}

internal class MacDecisionTestHost(
    @Volatile var data: PasteData,
) : MacShelfDecisionHost {
    @Volatile var session = MacSearchPasteSession(1, 1, 1)

    @Volatile var receiver: ReceiverPasteCapabilities? =
        ReceiverPasteCapabilities(
            session.inputSession,
            ReceiverCapabilityEvidence.USER_CONFIRMED,
            setOf(PasteContentKind.TEXT),
        )

    @Volatile var selection = listOf(1)

    @Volatile var query = SearchRequestFingerprint("", emptyList(), true, null)

    @Volatile var entryIndex = 1

    @Volatile var visible = true

    @Volatile var owned: Pair<Long, MacSearchPasteSession>? = null
    val writes: MutableList<PasteData> = java.util.Collections.synchronizedList(mutableListOf())
    var snapshotCalls = 0
    var plainFactories = 0
    var payload: (() -> PasteData?)? = null
    var commitBarrier: CompletableDeferred<Unit>? = null
    val commitEntered = CompletableDeferred<Unit>()

    override fun currentSession() = session.takeIf { visible }

    override fun snapshot(
        data: PasteData,
        session: MacSearchPasteSession,
    ): MacShelfDecisionInput? {
        snapshotCalls++
        return MacShelfDecisionInput(session, data, entryIndex, query, selection).takeIf(::isCurrent)
    }

    override fun isCurrent(input: MacShelfDecisionInput) =
        visible &&
            session == input.session &&
            input.entry === data &&
            input.entryIndex == entryIndex &&
            input.query == query &&
            input.selection == selection

    override fun beginDecision(
        requestId: Long,
        session: MacSearchPasteSession,
    ): Boolean {
        if (currentSession() !=
            session ||
            owned != null
        ) {
            return false
        }
        owned = requestId to session
        return true
    }

    override fun endDecision(
        requestId: Long,
        session: MacSearchPasteSession,
    ) {
        if (owned ==
            (requestId to session)
        ) {
            owned = null
        }
    }

    override fun ownsDecision(
        requestId: Long,
        session: MacSearchPasteSession,
    ) = owned == (requestId to session) && currentSession() == session

    override fun createPlainAction(payload: () -> PasteData?): suspend () -> Unit {
        plainFactories++
        this.payload = payload
        val frozen = session
        return {
            commitEntered.complete(Unit)
            commitBarrier?.await()
            // Same fake native generation publication boundary, independent from source visibility.
            if (session == frozen) payload()?.let { writes.add(it) }
        }
    }
}
