package com.destroyedteam.nemessixpaste.paste

import androidx.compose.foundation.ContextMenuState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import com.destroyedteam.nemessixpaste.app.DesktopAppWindowManager
import com.destroyedteam.nemessixpaste.i18n.DesktopCopywriter
import com.destroyedteam.nemessixpaste.i18n.GlobalCopywriter
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createUrlPasteItem
import com.destroyedteam.nemessixpaste.test.IntegrationTest
import com.destroyedteam.nemessixpaste.ui.contextmenu.MaterialContextMenuRepresentation
import com.destroyedteam.nemessixpaste.ui.paste.PasteDataScope
import com.destroyedteam.nemessixpaste.utils.getJsonUtils
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.jetbrains.skia.EncodedImageFormat
import java.io.File
import javax.swing.SwingUtilities
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Real menu/component/catalog; synthetic item and fake OS services. Not an installed-app capture. */
@IntegrationTest
@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class, ExperimentalCoroutinesApi::class)
class PlainTextPasteMenuRenderTest {
    @Suppress("unused")
    private val jsonUtils = getJsonUtils()

    @Test
    fun `plain text action is visible localized and clickable in light and dark menus`() {
        for (language in listOf("en", "zh")) {
            for (dark in listOf(false, true)) {
                val windowManager = mockk<DesktopAppWindowManager>(relaxed = true)
                every { windowManager.createSearchPasteAction(any(), any()) } answers { callOriginal() }
                every { windowManager.createMainPasteAction(any()) } answers { callOriginal() }
                val scope = CoroutineScope(UnconfinedTestDispatcher())
                val catalog = DesktopCopywriter(language)
                val copywriter =
                    mockk<GlobalCopywriter> {
                        every { getText(any()) } answers
                            { catalog.getText(firstArg()) }
                    }
                val service =
                    DesktopPasteMenuService(
                        appControl = mockk(relaxed = true),
                        appInfo = mockk(relaxed = true),
                        appWindowManager = windowManager,
                        copywriter = copywriter,
                        notificationManager = mockk(relaxed = true),
                        pasteboardService = mockk(relaxed = true),
                        pasteDao = mockk(relaxed = true),
                        pasteTagDao = mockk(relaxed = true),
                        pasteSearchViewModel = mockk(relaxed = true),
                        ocrModule = mockk(relaxed = true),
                        syncManager = mockk(relaxed = true),
                        taskSubmitter = mockk(relaxed = true),
                        uiSupport = mockk(relaxed = true),
                        userDataPathProvider = mockk(relaxed = true),
                        menuScope = scope,
                    )
                val item = createUrlPasteItem(url = "https://example.invalid/synthetic")
                val data =
                    PasteData(
                        id = 42L,
                        appInstanceId = "menu-render-test",
                        pasteAppearItem = item,
                        pasteCollection = PasteCollection(emptyList()),
                        pasteType = PasteType.URL_TYPE.type,
                        size = item.size,
                        hash = item.hash,
                        pasteState = PasteState.LOADED,
                    )
                val itemScope = mockk<PasteDataScope> { every { pasteData } returns data }
                val state = ContextMenuState().apply { status = ContextMenuState.Status.Open(Rect(24f, 24f, 25f, 25f)) }
                val scene =
                    edt {
                        ImageComposeScene(width = 360, height = 360, density = Density(1f)) {
                            MaterialTheme(colorScheme = if (dark) darkColorScheme() else lightColorScheme()) {
                                MaterialContextMenuRepresentation().Representation(
                                    state,
                                    service.sidePasteMenuItemsProvider(itemScope),
                                )
                            }
                        }
                    }
                try {
                    val label = catalog.getText("paste_plain_text")
                    await(scene) { nodes(scene).any { text(it).contains(label) } }
                    edt {
                        val labelNode = nodes(scene).single { text(it).contains(label) }
                        assertTrue(labelNode.boundsInRoot.width > 0)
                        assertTrue(labelNode.boundsInRoot.height > 0)
                        val output = File("build/reports/plain-text-menu").apply { mkdirs() }
                        scene.render(System.nanoTime()).use { image ->
                            image.encodeToData(EncodedImageFormat.PNG)!!.use { encoded ->
                                File(output, "$language-${if (dark) "dark" else "light"}.png").writeBytes(encoded.bytes)
                            }
                        }
                        val clickable =
                            generateSequence(labelNode) { it.parent }.firstOrNull {
                                it.config.getOrNull(SemanticsActions.OnClick) != null
                            }
                        assertNotNull(clickable).config[SemanticsActions.OnClick].action!!.invoke()
                        assertEquals(ContextMenuState.Status.Closed, state.status)
                    }
                    coVerify(exactly = 1) { windowManager.hideSearchWindowAndPaste(1, any()) }
                } finally {
                    edt { scene.close() }
                    scope.cancel()
                }
            }
        }
    }

    private fun text(node: SemanticsNode): List<String> =
        node.config.getOrNull(SemanticsProperties.Text).orEmpty().map {
            it.text
        }

    private fun nodes(scene: ImageComposeScene): List<SemanticsNode> {
        fun walk(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::walk)
        return scene.semanticsOwners.flatMap { walk(it.unmergedRootSemanticsNode) }
    }

    private fun await(
        scene: ImageComposeScene,
        ready: () -> Boolean,
    ) {
        val deadline = System.nanoTime() + 5_000_000_000L
        do {
            if (edt {
                    Snapshot.sendApplyNotifications()
                    repeat(3) { scene.render(System.nanoTime()).close() }
                    ready()
                }
            ) {
                return
            }
            Thread.sleep(10)
        } while (System.nanoTime() < deadline)
        error("Plain text menu action was not rendered")
    }

    private fun <T> edt(block: () -> T): T {
        if (SwingUtilities.isEventDispatchThread()) return block()
        var result: Result<T>? = null
        SwingUtilities.invokeAndWait { result = runCatching(block) }
        return result!!.getOrThrow()
    }
}
