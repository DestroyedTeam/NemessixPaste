package com.destroyedteam.nemessixpaste.paste

import com.destroyedteam.nemessixpaste.app.DesktopAppWindowManager
import com.destroyedteam.nemessixpaste.config.TestAppConfig
import com.destroyedteam.nemessixpaste.config.TestConfigManager
import com.destroyedteam.nemessixpaste.i18n.DesktopCopywriter
import com.destroyedteam.nemessixpaste.i18n.GlobalCopywriter
import com.destroyedteam.nemessixpaste.i18n.SupportedLanguages
import com.destroyedteam.nemessixpaste.notification.MessageType
import com.destroyedteam.nemessixpaste.notification.NotificationManager
import com.destroyedteam.nemessixpaste.paste.extract.ExtractedSubItem
import com.destroyedteam.nemessixpaste.paste.extract.SubItemExtractorService
import com.destroyedteam.nemessixpaste.paste.extract.SubItemKind
import com.destroyedteam.nemessixpaste.paste.extract.SubItemPayload
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createHtmlPasteItem
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createRtfPasteItem
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createTextPasteItem
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createUrlPasteItem
import com.destroyedteam.nemessixpaste.paste.item.PasteItem
import com.destroyedteam.nemessixpaste.paste.item.TextPasteItem
import com.destroyedteam.nemessixpaste.ui.paste.PasteDataScope
import com.destroyedteam.nemessixpaste.utils.getJsonUtils
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class DesktopPasteMenuServiceTest {
    @Suppress("unused")
    private val jsonUtils = getJsonUtils()

    private val windowManager = mockk<DesktopAppWindowManager>(relaxed = true)

    init {
        every { windowManager.createSearchPasteAction(any(), any()) } answers { callOriginal() }
        every { windowManager.createMainPasteAction(any()) } answers { callOriginal() }
    }

    private val pasteboard = mockk<PasteboardService>()
    private val notifications = mockk<NotificationManager>(relaxed = true)
    private val copywriter = mockk<GlobalCopywriter> { every { getText(any()) } answers { firstArg() } }

    private fun service(
        scope: CoroutineScope,
        subItemExtractorService: SubItemExtractorService? = null,
    ): DesktopPasteMenuService =
        DesktopPasteMenuService(
            appControl = mockk(relaxed = true),
            appInfo = mockk(relaxed = true),
            appWindowManager = windowManager,
            copywriter = copywriter,
            notificationManager = notifications,
            pasteboardService = pasteboard,
            pasteDao = mockk(relaxed = true),
            pasteTagDao = mockk(relaxed = true),
            pasteSearchViewModel = mockk(relaxed = true),
            ocrModule = mockk(relaxed = true),
            syncManager = mockk(relaxed = true),
            taskSubmitter = mockk(relaxed = true),
            uiSupport = mockk(relaxed = true),
            userDataPathProvider = mockk(relaxed = true),
            menuScope = scope,
            subItemExtractorService = subItemExtractorService,
        )

    @Test
    fun `regular main and shelf paste reject a producer with no writable payload`() =
        runTest {
            var prepared: Boolean? = null
            every { pasteboard.configManager } returns TestConfigManager(TestAppConfig())
            coEvery { pasteboard.tryWritePasteboard(any<PasteData>(), any(), any(), any(), any()) } returns
                Result.success(null)
            coEvery { windowManager.hideSearchWindowAndPaste(1, any()) } coAnswers {
                prepared = secondArg<suspend (Int, PasteboardCommit) -> Boolean>()(0, PasteboardCommit.IMMEDIATE)
            }
            coEvery { windowManager.hideMainWindowAndPaste(any()) } coAnswers {
                prepared = firstArg<suspend () -> Boolean>()()
            }
            val service = service(this)
            service.quickPasteFromSearchWindow(link())
            verify(exactly = 1) { windowManager.createSearchPasteAction(1, any()) }
            assertEquals(null, prepared)
            advanceUntilIdle()
            assertEquals(false, prepared)
            prepared = null
            service.quickPasteFromMainWindow(link())
            verify(exactly = 1) { windowManager.createMainPasteAction(any()) }
            assertEquals(null, prepared)
            advanceUntilIdle()
            assertEquals(false, prepared)
        }

    @Test
    fun `both history menus place plain text after Copy only for loaded convertible content`() =
        runTest {
            val service = service(this)
            val rtf = history(createRtfPasteItem(rtf = "{\\rtf1 fixture}"))
            val fixtures =
                listOf(
                    link() to true,
                    history(createHtmlPasteItem(html = "<b>fixture</b>")) to true,
                    history(createTextPasteItem(text = " \tfixture\r\n")) to true,
                    rtf.copy(pasteCollection = PasteCollection(listOf(createTextPasteItem(text = "fixture")))) to true,
                    rtf to false,
                )
            for ((fixture, convertible) in fixtures) {
                for (state in listOf(PasteState.LOADED, PasteState.LOADING)) {
                    val data = fixture.copy(pasteState = state)
                    val menus =
                        listOf(
                            service.mainPasteMenuItemsProvider(data)(),
                            service.sidePasteMenuItemsProvider(scope(data))(),
                        )
                    for (items in menus) {
                        val labels = items.map { it.label }
                        assertEquals("copy", labels.first())
                        if (state == PasteState.LOADED && convertible) {
                            assertEquals("paste_plain_text", labels[1])
                            assertEquals(1, labels.count { it == "paste_plain_text" })
                        } else {
                            assertFalse("paste_plain_text" in labels)
                        }
                    }
                }
            }
            coVerify(exactly = 0) { pasteboard.tryWritePasteboard(any<PasteData>(), any(), any(), any(), any()) }
        }

    @Test
    fun `a declared type cannot authorize a different primary representation`() =
        runTest {
            val service = service(this)
            for (type in listOf(PasteType.HTML_TYPE, PasteType.TEXT_TYPE, PasteType.RTF_TYPE)) {
                val invalid = link().copy(pasteType = type.type)
                for (items in listOf(
                    service.mainPasteMenuItemsProvider(invalid)(),
                    service.sidePasteMenuItemsProvider(scope(invalid))(),
                )) {
                    assertFalse("paste_plain_text" in items.map { it.label })
                }
            }
            coVerify(exactly = 0) { pasteboard.tryWritePasteboard(any<PasteData>(), any(), any(), any(), any()) }
        }

    @Test
    fun `shelf action uses clicked item after selection changes and forwards owned clipboard commit`() =
        runTest {
            val clicked = link(id = 42L)
            val itemScope = scope(clicked)
            val service = service(this)
            val action = service.sidePasteMenuItemsProvider(itemScope)().single { it.label == "paste_plain_text" }
            every { itemScope.pasteData } returns link(id = 99L)
            val commit =
                PasteboardCommit { publication ->
                    publication()
                    true
                }
            var prepared = false
            coEvery { windowManager.hideSearchWindowAndPaste(1, any()) } coAnswers {
                prepared = secondArg<suspend (Int, PasteboardCommit) -> Boolean>()(0, commit)
            }
            coEvery { pasteboard.tryWritePasteboard(any<PasteData>(), true, true, true, any()) } coAnswers {
                val payload = firstArg<PasteData>()
                assertEquals(clicked.id, payload.id)
                assertEquals(
                    "https://example.invalid/42?q=a%20b",
                    assertIs<TextPasteItem>(payload.pasteAppearItem).text,
                )
                assertTrue(payload.pasteCollection.pasteItems.isEmpty())
                assertSame(commit, arg<PasteboardCommit>(4))
                Result.success(Unit)
            }
            action.onClick()
            // Work is queued rather than performing clipboard/HTML work on the menu event thread.
            assertFalse(prepared)
            advanceUntilIdle()
            assertTrue(prepared)
            coVerify(exactly = 1) { windowManager.hideSearchWindowAndPaste(1, any()) }
            coVerify(exactly = 0) { windowManager.hideMainWindowAndPaste(any()) }
            coVerify(exactly = 1) { pasteboard.tryWritePasteboard(any<PasteData>(), true, true, true, commit) }
        }

    @Test
    fun `main history action uses main window focus restore path`() =
        runTest {
            var prepared = false
            coEvery { windowManager.hideMainWindowAndPaste(any()) } coAnswers {
                prepared = firstArg<suspend () -> Boolean>()()
            }
            coEvery {
                pasteboard.tryWritePasteboard(
                    any<PasteData>(),
                    true,
                    true,
                    true,
                    PasteboardCommit.IMMEDIATE,
                )
            } returns
                Result.success(Unit)
            service(this).mainPasteMenuItemsProvider(link())().single { it.label == "paste_plain_text" }.onClick()
            advanceUntilIdle()
            assertTrue(prepared)
            coVerify(exactly = 0) { windowManager.hideSearchWindowAndPaste(any(), any()) }
        }

    @Test
    fun `empty conversion restores without paste and does not publish stale clipboard`() =
        runTest {
            var prepared: Boolean? = null
            coEvery { windowManager.hideSearchWindowAndPaste(1, any()) } coAnswers {
                prepared = secondArg<suspend (Int, PasteboardCommit) -> Boolean>()(0, PasteboardCommit.IMMEDIATE)
            }
            val data = history(createHtmlPasteItem(html = "<img src='https://example.invalid/image'>"))
            service(this).sidePasteMenuItemsProvider(scope(data))().single { it.label == "paste_plain_text" }.onClick()
            advanceUntilIdle()
            assertEquals(false, prepared)
            coVerify(exactly = 0) { pasteboard.tryWritePasteboard(any<PasteData>(), any(), any(), any(), any()) }
            verify(exactly = 1) { notifications.sendNotification(any(), any(), any(), any()) }
        }

    @Test
    fun `rejected clipboard write never authorizes paste`() =
        runTest {
            var prepared: Boolean? = null
            coEvery { windowManager.hideSearchWindowAndPaste(1, any()) } coAnswers {
                prepared = secondArg<suspend (Int, PasteboardCommit) -> Boolean>()(0, PasteboardCommit { false })
            }
            coEvery { pasteboard.tryWritePasteboard(any<PasteData>(), true, true, true, any()) } returns
                Result.failure(IllegalStateException("Clipboard ownership expired"))
            service(
                this,
            ).sidePasteMenuItemsProvider(scope(link()))().single { it.label == "paste_plain_text" }.onClick()
            advanceUntilIdle()
            assertEquals(false, prepared)
        }

    @Test
    fun `producer returning no writable flavor never authorizes paste`() =
        runTest {
            var prepared: Boolean? = null
            coEvery { windowManager.hideSearchWindowAndPaste(1, any()) } coAnswers {
                prepared = secondArg<suspend (Int, PasteboardCommit) -> Boolean>()(0, PasteboardCommit.IMMEDIATE)
            }
            coEvery { pasteboard.tryWritePasteboard(any<PasteData>(), true, true, true, any()) } returns
                Result.success(null)
            service(
                this,
            ).sidePasteMenuItemsProvider(scope(link()))().single { it.label == "paste_plain_text" }.onClick()
            advanceUntilIdle()
            assertEquals(false, prepared)
        }

    @Test
    fun `cancelled action propagates cancellation rather than reporting success`() =
        runTest {
            var cancelled: CancellationException? = null
            coEvery { windowManager.hideSearchWindowAndPaste(1, any()) } coAnswers {
                try {
                    secondArg<suspend (Int, PasteboardCommit) -> Boolean>()(0, PasteboardCommit.IMMEDIATE)
                } catch (exception: CancellationException) {
                    cancelled = exception
                }
            }
            coEvery { pasteboard.tryWritePasteboard(any<PasteData>(), true, true, true, any()) } throws
                CancellationException("Recalled again")
            service(
                this,
            ).sidePasteMenuItemsProvider(scope(link()))().single { it.label == "paste_plain_text" }.onClick()
            advanceUntilIdle()
            assertNotNull(cancelled)
            verify(exactly = 0) { notifications.sendNotification(any(), any(), any(), any()) }
        }

    @Test
    fun `pasteExtractedSubItems notifies with paste_failed when builder returns null or throws IOException`() =
        runTest {
            val subItem =
                ExtractedSubItem(
                    id = "file-1",
                    kind = SubItemKind.TEXT,
                    displayName = "note.txt",
                    extension = "txt",
                    sizeBytes = 5L,
                    sourceLabel = "Text",
                    payload = SubItemPayload.TextContent("hello"),
                )
            val titleProviders = mutableListOf<(GlobalCopywriter) -> String>()
            every {
                notifications.sendNotification(
                    title = capture(titleProviders),
                    message = any(),
                    messageType = MessageType.Error,
                    duration = any(),
                )
            } returns Unit

            // Case 1: buildPasteItemForSubItems returns null
            val nullExtractor =
                mockk<SubItemExtractorService> {
                    every { buildPasteItemForSubItems(listOf(subItem)) } returns null
                }
            var preparedNull: Boolean? = null
            coEvery { windowManager.hideSearchWindowAndPaste(1, any()) } coAnswers {
                preparedNull = secondArg<suspend (Int, PasteboardCommit) -> Boolean>()(0, PasteboardCommit.IMMEDIATE)
            }
            service(this, subItemExtractorService = nullExtractor)
                .pasteExtractedSubItems(listOf(subItem), fromSearchWindow = true)
            advanceUntilIdle()
            assertEquals(false, preparedNull)

            // Case 2: buildPasteItemForSubItems throws IOException
            val throwingExtractor =
                mockk<SubItemExtractorService> {
                    every { buildPasteItemForSubItems(listOf(subItem)) } throws IOException("disk full")
                }
            var preparedThrow: Boolean? = null
            coEvery { windowManager.hideMainWindowAndPaste(any()) } coAnswers {
                preparedThrow = firstArg<suspend () -> Boolean>()()
            }
            service(this, subItemExtractorService = throwingExtractor)
                .pasteExtractedSubItems(listOf(subItem), fromSearchWindow = false)
            advanceUntilIdle()
            assertEquals(false, preparedThrow)

            assertEquals(2, titleProviders.size, "both null and IOException must trigger paste_failed notification")
            coVerify(exactly = 0) { pasteboard.tryWritePasteboard(any<PasteData>(), any(), any(), any(), any()) }

            // Verify every supported locale resolves a non-empty paste_failed string cleanly.
            assertEquals(10, SupportedLanguages.LANGUAGE_LIST.size)
            for (lang in SupportedLanguages.LANGUAGE_LIST) {
                val catalog = DesktopCopywriter(lang)
                val localizedCopywriter =
                    mockk<GlobalCopywriter> {
                        every { getText(any()) } answers { catalog.getText(firstArg()) }
                    }
                for (provider in titleProviders) {
                    val resolved = provider(localizedCopywriter)
                    assertTrue(
                        resolved.isNotBlank() && resolved != "paste_failed",
                        "locale=$lang must provide non-empty localized paste_failed translation, got '$resolved'",
                    )
                }
            }
        }

    private fun scope(data: PasteData): PasteDataScope = mockk { every { pasteData } returns data }

    private fun link(id: Long = 42L): PasteData =
        history(createUrlPasteItem(url = "https://example.invalid/$id?q=a%20b")).copy(id = id)

    private fun history(item: PasteItem): PasteData =
        PasteData(
            id = 42L,
            appInstanceId = "menu-test",
            pasteAppearItem = item,
            pasteCollection = PasteCollection(emptyList()),
            pasteType = item.getPasteType().type,
            size = item.size,
            hash = item.hash,
            pasteState = PasteState.LOADED,
        )
}
