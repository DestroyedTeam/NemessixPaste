package com.destroyedteam.nemessixpaste.ui.paste.side

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.destroyedteam.nemessixpaste.app.MacSearchPasteSession
import com.destroyedteam.nemessixpaste.i18n.Copywriter
import com.destroyedteam.nemessixpaste.i18n.DesktopCopywriter
import com.destroyedteam.nemessixpaste.i18n.GlobalCopywriter
import com.destroyedteam.nemessixpaste.i18n.Language
import com.destroyedteam.nemessixpaste.paste.MacDecisionTestHost
import com.destroyedteam.nemessixpaste.paste.MacShelfChoiceReason
import com.destroyedteam.nemessixpaste.paste.MacShelfPasteChoiceState
import com.destroyedteam.nemessixpaste.paste.MacShelfPasteDecisionController
import com.destroyedteam.nemessixpaste.paste.MacShelfReceiverCapabilityProvider
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createTextPasteItem
import com.destroyedteam.nemessixpaste.ui.LocalThemeExtState
import com.destroyedteam.nemessixpaste.ui.LocalThemeState
import com.destroyedteam.nemessixpaste.ui.paste.side.preview.MacShelfTestFixtures
import com.destroyedteam.nemessixpaste.ui.search.side.LocalShelfRuntimeTarget
import com.destroyedteam.nemessixpaste.ui.theme.ThemeColor
import com.destroyedteam.nemessixpaste.ui.theme.ThemeExt
import com.destroyedteam.nemessixpaste.ui.theme.ThemeState
import com.destroyedteam.nemessixpaste.utils.getJsonUtils
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.jetbrains.skia.EncodedImageFormat
import org.koin.compose.KoinIsolatedContext
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import java.io.File
import javax.swing.SwingUtilities
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Production component/Popup and real headless keys, NOT native AWT/AX/focus acceptance. */
@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class MacShelfPasteChoiceTest {
    @Suppress("unused")
    private val bootstrap = getJsonUtils()
    private val base =
        MacShelfPasteChoiceState(1, 57, MacSearchPasteSession(1, 1, 1), MacShelfChoiceReason.EXPLICIT_PLAIN, true, null)

    @Test
    fun `real content renders frozen local copy light dark disabled and scaled without clipping`() {
        for (lang in listOf("en", "zh", "zh_hant")) {
            for (dark in listOf(false, true)) {
                val catalog = Catalog(lang)
                val scene = contentScene(base, catalog, dark)
                try {
                    await(
                        scene,
                    ) { tagged(scene, "cancel").any { it.config.getOrNull(SemanticsProperties.Focused) == true } }
                    edt {
                        assertTrue(tagged(scene, "confirm").isNotEmpty())
                        assertTrue(nodes(scene).any { text(it) == catalog.getText("paste_choice_mac_explicit_title") })
                        save(scene, "phase2-explicit-$lang-${if (dark) "dark" else "light"}")
                    }
                } finally {
                    edt { scene.close() }
                }
            }
        }
        for (reason in listOf(MacShelfChoiceReason.NO_PLAIN, MacShelfChoiceReason.STALE_TARGET)) {
            val scene = contentScene(base.copy(reason = reason, canConfirm = false), Catalog("zh"), true, 2f)
            try {
                await(scene) { tagged(scene, "cancel").isNotEmpty() }
                edt {
                    assertTrue(tagged(scene, "confirm").single().config.contains(SemanticsProperties.Disabled))
                    val confirm = tagged(scene, "confirm").single()
                    val label = tagged(scene, "confirm-label").single()
                    assertTrue(label.boundsInRoot.bottom <= confirm.boundsInRoot.bottom)
                    assertTrue(label.boundsInRoot.width <= confirm.boundsInRoot.width)
                    val layouts = mutableListOf<TextLayoutResult>()
                    assertTrue(label.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layouts))
                    val layout = layouts.single()
                    println(
                        "CI_DIAG overflow=${layout.hasVisualOverflow} lines=${layout.lineCount} size=${layout.size} " +
                            "constraints=${layout.layoutInput.constraints} scale=${layout.layoutInput.density} " +
                            "text=${layout.layoutInput.text} label=${label.boundsInRoot} confirm=${confirm.boundsInRoot}",
                    )
                    repeat(layout.lineCount) { i ->
                        println(
                            "CI_DIAG line$i start=${layout.getLineStart(
                                i,
                            )} end=${layout.getLineEnd(i)} right=${layout.getLineRight(i)}",
                        )
                    }
                    assertFalse(layout.hasVisualOverflow)
                    assertTrue(layout.lineCount > 1)
                    assertEquals(layout.layoutInput.text.length, layout.getLineEnd(layout.lineCount - 1))
                    val dialog = tagged(scene, "dialog").single()
                    val description = tagged(scene, "description").single()
                    assertTrue(description.boundsInRoot.bottom <= dialog.boundsInRoot.bottom)
                    assertTrue(description.boundsInRoot.width > 0f)
                    save(scene, "phase2-$reason-200percent")
                }
            } finally {
                edt { scene.close() }
            }
        }
    }

    @Test
    fun `actual production popup Cancel Enter Tab ShiftTab Escape and outside never silently confirm`() =
        runBlocking {
            val data =
                MacShelfTestFixtures.history(
                    createTextPasteItem(text = "  exact\r\n"),
                    MacShelfTestFixtures.files("private/report.pdf"),
                )
            val host = MacDecisionTestHost(data)
            host.receiver = null
            val controller =
                MacShelfPasteDecisionController(
                    "macos",
                    host,
                    MacShelfReceiverCapabilityProvider { null },
                    CoroutineScope(
                        SupervisorJob() + Dispatchers.Default,
                    ),
                )
            val catalog = Catalog("zh")
            val application = koinApplication { modules(module { single<GlobalCopywriter> { catalog } }) }
            val theme = theme(false)
            val scene =
                edt {
                    ImageComposeScene(800, 500, Density(1f)) {
                        KoinIsolatedContext(application) {
                            CompositionLocalProvider(
                                LocalThemeState provides theme,
                                LocalThemeExtState provides ThemeExt.buildThemeExt(false),
                                LocalShelfRuntimeTarget provides "macos",
                                LocalMacShelfPasteDecisionController provides controller,
                            ) {
                                MaterialTheme(colorScheme = theme.colorScheme) {
                                    // Second actual card geometry, not first card. No native owner in headless.
                                    MacShelfDecisionPopupForCard(data, Rect(300f, 280f, 526f, 506f)) {}
                                }
                            }
                        }
                    }
                }
            try {
                suspend fun open() {
                    controller.createPasteAction(
                        data,
                        explicitPlain = true,
                        originalAction = { error("no original") },
                    )()
                    await(
                        scene,
                    ) { tagged(scene, "cancel").any { it.config.getOrNull(SemanticsProperties.Focused) == true } }
                }
                open()
                edt { send(scene, Key.Enter) }
                await(scene) { controller.state.value == null }
                assertEquals(0, host.writes.size)
                open()
                edt { send(scene, Key.Tab) }
                await(
                    scene,
                ) { tagged(scene, "confirm").any { it.config.getOrNull(SemanticsProperties.Focused) == true } }
                edt { send(scene, Key.Tab, shift = true) }
                await(
                    scene,
                ) { tagged(scene, "cancel").any { it.config.getOrNull(SemanticsProperties.Focused) == true } }
                edt { send(scene, Key.Tab, shift = true) }
                await(
                    scene,
                ) { tagged(scene, "confirm").any { it.config.getOrNull(SemanticsProperties.Focused) == true } }
                edt {
                    assertTrue(scene.sendKeyEvent(KeyEvent(Key.DirectionLeft, KeyEventType.KeyDown)))
                    assertTrue(scene.sendKeyEvent(KeyEvent(Key.DirectionLeft, KeyEventType.KeyUp)))
                    save(scene, "phase2-popup-second-card")
                    send(scene, Key.Escape)
                }
                await(scene) { controller.state.value == null }
                assertEquals(0, host.writes.size)
                open()
                edt {
                    scene.sendPointerEvent(PointerEventType.Press, Offset(5f, 490f))
                    scene.sendPointerEvent(PointerEventType.Release, Offset(5f, 490f))
                }
                await(scene) { controller.state.value == null }
                assertEquals(0, host.writes.size)
                open()
                edt { send(scene, Key.Tab) }
                await(
                    scene,
                ) { tagged(scene, "confirm").any { it.config.getOrNull(SemanticsProperties.Focused) == true } }
                edt {
                    send(scene, Key.Enter)
                    send(scene, Key.Enter)
                }
                await(scene) { host.writes.size == 1 && controller.state.value == null }
                assertEquals(listOf(1), host.selection)
            } finally {
                controller.close()
                edt { scene.close() }
                application.close()
            }
        }

    @Test
    fun `disabled confirmation keeps both Tab directions on safe Cancel and consumes Enter there`() {
        var cancelled = 0
        var confirmed = 0
        val scene =
            contentScene(
                base.copy(
                    reason = MacShelfChoiceReason.NO_PLAIN,
                    canConfirm = false,
                ),
                Catalog("en"),
                false,
                onCancel = {
                    cancelled++
                },
                onConfirm = { confirmed++ },
            )
        try {
            await(scene) { tagged(scene, "cancel").any { it.config.getOrNull(SemanticsProperties.Focused) == true } }
            edt {
                send(scene, Key.Tab)
                send(scene, Key.Tab, shift = true)
                send(scene, Key.Enter)
            }
            assertEquals(1, cancelled)
            assertEquals(0, confirmed)
        } finally {
            edt { scene.close() }
        }
    }

    @Test
    fun `placement follows non first card and clamps negative display and scaled work area`() {
        val work = IntRect(-1000, -700, 800, 500)
        val first =
            macShelfPopupPlacement(
                MacShelfPopupGeometry(IntRect(26, 250, 252, 476), work),
                IntSize(470, 185),
                12,
                7,
                12,
            )
        val second =
            macShelfPopupPlacement(
                MacShelfPopupGeometry(IntRect(506, 250, 732, 476), work),
                IntSize(470, 185),
                12,
                7,
                12,
            )
        assertEquals(26, first.offset.x)
        assertEquals(318, second.offset.x)
        assertEquals(301, second.arrowCenter)
        assertEquals(-190, second.offset.y)
        val negative =
            macShelfPopupPlacement(
                MacShelfPopupGeometry(IntRect(-1200, 250, -974, 476), work),
                IntSize(470, 185),
                12,
                7,
                12,
            )
        assertEquals(-988, negative.offset.x)
        val scaled =
            macShelfPopupPlacement(
                MacShelfPopupGeometry(IntRect(1012, 500, 1464, 952), IntRect(-2000, -1400, 1600, 1000)),
                IntSize(940, 370),
                24,
                14,
                24,
            )
        assertEquals(second.offset.x * 2, scaled.offset.x)
        assertEquals(second.offset.y * 2, scaled.offset.y)
        assertEquals(second.arrowCenter * 2, scaled.arrowCenter)
    }

    @Test
    fun `Windows Linux render no decision component and generic risk reuses frozen operation copy`() {
        for (target in listOf("windows", "linux-generic")) {
            val scene = contentScene(base, Catalog("en"), false, target = target)
            try {
                edt {
                    repeat(3) { scene.render(System.nanoTime()).close() }
                    assertTrue(tagged(scene, "dialog").isEmpty())
                }
            } finally {
                edt { scene.close() }
            }
        }
        val catalog = Catalog("zh")
        val copy =
            macShelfChoiceCopy(
                base.copy(reason = MacShelfChoiceReason.VERIFIED_RISK, receiverIsPlainOnly = false),
                catalog,
            )
        assertEquals(catalog.getText("paste_choice_mac_explicit_title"), copy.title)
        assertEquals(catalog.getText("paste_choice_mac_evidence"), copy.warning)
        assertFalse(copy.title.contains("仅接收"))
    }

    private fun contentScene(
        state: MacShelfPasteChoiceState,
        catalog: Catalog,
        dark: Boolean,
        textScale: Float = 1f,
        target: String = "macos",
        onCancel: () -> Unit = {
        },
        onConfirm: () -> Unit = {},
    ): ImageComposeScene {
        val theme = theme(dark)
        return edt {
            ImageComposeScene(520, 560, Density(1f, textScale)) {
                CompositionLocalProvider(
                    LocalThemeState provides theme,
                    LocalThemeExtState provides ThemeExt.buildThemeExt(dark),
                    LocalShelfRuntimeTarget provides target,
                ) {
                    MaterialTheme(colorScheme = theme.colorScheme) {
                        Box(
                            Modifier.padding(16.dp),
                        ) { MacShelfPasteChoiceBody(state, catalog, { onCancel() }, onConfirm) }
                    }
                }
            }
        }
    }

    private fun theme(dark: Boolean) =
        ThemeState.createThemeState(
            object : ThemeColor {
                override val name = "phase2-fixture"
                override val lightColorScheme = lightColorScheme()
                override val darkColorScheme = darkColorScheme()
            },
            false,
            dark,
            false,
        )

    private fun send(
        scene: ImageComposeScene,
        key: Key,
        shift: Boolean = false,
    ) {
        scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyDown, isShiftPressed = shift))
        scene.sendKeyEvent(KeyEvent(key, KeyEventType.KeyUp, isShiftPressed = shift))
        Snapshot.sendApplyNotifications()
        repeat(3) { scene.render(System.nanoTime()).close() }
    }

    private fun nodes(scene: ImageComposeScene): List<SemanticsNode> {
        fun walk(n: SemanticsNode): List<SemanticsNode> = listOf(n) + n.children.flatMap(::walk)
        return scene.semanticsOwners.flatMap { walk(it.unmergedRootSemanticsNode) }
    }

    private fun tagged(
        scene: ImageComposeScene,
        suffix: String,
    ) = nodes(scene).filter {
        it.config.getOrNull(SemanticsProperties.TestTag) ==
            "uios.mac-compatibility.$suffix"
    }

    private fun text(node: SemanticsNode) =
        node.config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString {
            it.text
        }

    private fun save(
        scene: ImageComposeScene,
        name: String,
    ) {
        val dir = System.getProperty("nemessixpaste.macB1EvidenceDir")?.let(::File) ?: return
        dir.mkdirs()
        scene.render(System.nanoTime()).use { image ->
            image.encodeToData(EncodedImageFormat.PNG)!!.use { File(dir, "$name.png").writeBytes(it.bytes) }
        }
        File(
            dir,
            "$name.semantics.txt",
        ).writeText(nodes(scene).joinToString("\n") { "${it.boundsInRoot}: ${it.config}" })
    }

    private fun await(
        scene: ImageComposeScene,
        condition: () -> Boolean,
    ) {
        val deadline = System.nanoTime() + 5_000_000_000L
        do {
            if (edt {
                    Snapshot.sendApplyNotifications()
                    repeat(3) { scene.render(System.nanoTime()).close() }
                    condition()
                }
            ) {
                return
            }
            Thread.sleep(10)
        } while (System.nanoTime() <
            deadline
        )
        error("Phase2 production component did not settle")
    }

    private fun <T> edt(block: () -> T): T {
        if (SwingUtilities.isEventDispatchThread())return block()
        var result: Result<T>? = null
        SwingUtilities.invokeAndWait {
            result =
                runCatching(block)
        }
        return result!!.getOrThrow()
    }

    private class Catalog(
        language: String,
    ) : GlobalCopywriter,
        Copywriter by DesktopCopywriter(language) {
        override fun switchLanguage(language: String) = Unit

        override fun getAllLanguages(): List<Language> = emptyList()
    }
}
