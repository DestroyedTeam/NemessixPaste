package com.destroyedteam.nemessixpaste.ui.paste.side.preview

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.destroyedteam.nemessixpaste.i18n.Copywriter
import com.destroyedteam.nemessixpaste.i18n.DesktopCopywriter
import com.destroyedteam.nemessixpaste.i18n.GlobalCopywriter
import com.destroyedteam.nemessixpaste.i18n.Language
import com.destroyedteam.nemessixpaste.notification.NotificationManager
import com.destroyedteam.nemessixpaste.paste.PasteData
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createHtmlPasteItem
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createRtfPasteItem
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createTextPasteItem
import com.destroyedteam.nemessixpaste.paste.item.PasteItemReader
import com.destroyedteam.nemessixpaste.paste.item.UpdatePasteItemHelper
import com.destroyedteam.nemessixpaste.ui.LocalThemeExtState
import com.destroyedteam.nemessixpaste.ui.LocalThemeState
import com.destroyedteam.nemessixpaste.ui.paste.PasteDataScope
import com.destroyedteam.nemessixpaste.ui.paste.side.LocalSidePasteAccessiblePreview
import com.destroyedteam.nemessixpaste.ui.paste.side.sidePasteAccessibleTitle
import com.destroyedteam.nemessixpaste.ui.search.side.LocalShelfRuntimeTarget
import com.destroyedteam.nemessixpaste.ui.theme.AppUIColors
import com.destroyedteam.nemessixpaste.ui.theme.ThemeColor
import com.destroyedteam.nemessixpaste.ui.theme.ThemeExt
import com.destroyedteam.nemessixpaste.ui.theme.ThemeState
import com.destroyedteam.nemessixpaste.utils.getJsonUtils
import io.mockk.every
import io.mockk.mockk
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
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

/** Actual card preview/layout/metadata; synthetic focusable parent and fake services. No native UI. */
@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class MacShelfContentRenderTest {
    @Suppress("unused")
    private val jsonBootstrap = getJsonUtils()

    @Test
    fun realMacPreviewRendersOneBodyAndNamedFilesInBothThemesAndCompactCards() {
        val data =
            MacShelfTestFixtures.history(
                createTextPasteItem(
                    text = "Please check the release screenshot and notes.\nKeep the original content.",
                    extraInfo = buildJsonObject { put("name", "Release note") },
                ),
                MacShelfTestFixtures.files("private/report.pdf"),
                MacShelfTestFixtures.image("private/screen.png"),
                MacShelfTestFixtures.files("private/archive.zip", "c.csv", "d.txt"),
            )
        val original = data.toStoredJson()
        for (language in listOf("en", "zh", "zh_hant")) {
            val catalog = TestGlobalCopywriter(language)
            for (dark in listOf(false, true)) {
                for (height in listOf(170, 200, 226)) {
                    val fixture = scene(data, catalog, dark, height)
                    val scene = fixture.scene
                    try {
                        await(scene) { tagged(scene, "uios.mac-content.body").isNotEmpty() }
                        edt {
                            val visible = if (height == 170) 1 else 2
                            val all = nodes(scene)
                            val option =
                                all.single {
                                    it.config.getOrNull(SemanticsProperties.TestTag) ==
                                        "mac-b1-test-option"
                                }
                            val accessibleName = option.config[SemanticsProperties.ContentDescription].joinToString()
                            save(scene, "$language-${if (dark) "dark" else "light"}-$height-files")
                            assertTrue(option.config[SemanticsProperties.Selected])
                            assertTrue(accessibleName.startsWith("Release note:"))
                            assertTrue(all.any { text(it) == "Release note" })
                            assertTrue(
                                accessibleName.contains(
                                    catalog.getText(
                                        "paste_card_mac_file_count_accessible",
                                        5,
                                        visible,
                                        5 - visible,
                                    ),
                                ),
                                "language=$language dark=$dark height=$height actual=$accessibleName",
                            )
                            assertTrue(accessibleName.contains("PDF report.pdf"))
                            if (visible ==
                                2
                            ) {
                                assertTrue(
                                    accessibleName.contains("${catalog.getText("paste_card_mac_image")} screen.png"),
                                )
                            }
                            assertEquals(1, tagged(scene, "uios.mac-content.body").size)
                            assertEquals(
                                visible,
                                (0..1).count { tagged(scene, "uios.mac-content.file-$it").isNotEmpty() },
                            )
                            assertEquals("+${5 - visible}", text(tagged(scene, "uios.mac-content.remainder").single()))
                            val bodyTop = calculateSidePasteCardLayout(height.toFloat()).previewTopDp
                            val bodyBottom = bodyTop + calculateSidePasteCardLayout(height.toFloat()).previewHeightDp
                            for (node in all.filter {
                                it.config.getOrNull(SemanticsProperties.TestTag)?.startsWith("uios.mac-content.") ==
                                    true
                            }) {
                                assertFalse(node.config.contains(SemanticsActions.OnClick), "File rows must be inert")
                                assertTrue(node.boundsInRoot.left >= 12f - 0.01f)
                                assertTrue(node.boundsInRoot.right <= 214f + 0.01f)
                                assertTrue(node.boundsInRoot.top >= bodyTop - 0.01f)
                                assertTrue(
                                    node.boundsInRoot.bottom <= bodyBottom + 0.01f,
                                    "${node.config}: ${node.boundsInRoot} outside $bodyBottom",
                                )
                            }
                            save(scene, "$language-${if (dark) "dark" else "light"}-$height-files")
                        }
                    } finally {
                        edt { scene.close() }
                        fixture.application.close()
                    }
                }
            }
        }
        assertEquals(original, data.toStoredJson())
    }

    @Test
    fun unknownRtfdAndAlternativeFormatsAreNotRenderedAsZeroOrMultipleAttachments() {
        val catalog = TestGlobalCopywriter("en")
        val rtfd =
            createRtfPasteItem(
                rtf = "{\\rtf1 b1-render-rtfd}",
                extraInfo = buildJsonObject { put("rawRtfdBase64V1", "opaque") },
            )
        val rich =
            MacShelfTestFixtures.history(
                createTextPasteItem(text = "body"),
                createHtmlPasteItem(html = "<p>body</p>"),
                createRtfPasteItem(rtf = "{\\rtf1 body}"),
            )
        for ((name, data) in listOf("rtfd-unknown" to MacShelfTestFixtures.history(rtfd), "rich-formats" to rich)) {
            for (dark in listOf(false, true)) {
                val fixture = scene(data, catalog, dark, 226)
                val scene = fixture.scene
                try {
                    await(scene) { tagged(scene, "uios.mac-content.body").isNotEmpty() }
                    edt {
                        val speech =
                            tagged(
                                scene,
                                "mac-b1-test-option",
                            ).single().config[SemanticsProperties.ContentDescription].joinToString()
                        if (name == "rtfd-unknown") {
                            assertTrue(speech.contains(catalog.getText("paste_card_mac_rtfd_unknown")))
                            assertFalse(speech.contains("0 total"))
                            assertTrue(tagged(scene, "uios.mac-content.file-0").isEmpty())
                        } else {
                            assertTrue(speech.contains("TEXT / HTML / RTF"))
                            assertTrue(tagged(scene, "uios.mac-content.files").isEmpty())
                        }
                        save(scene, "$name-${if (dark) "dark" else "light"}")
                    }
                } finally {
                    edt { scene.close() }
                    fixture.application.close()
                }
            }
        }
    }

    @Test
    fun incompleteSourcesHaveALowerBoundAndNoVisualOrSpokenRemainingCount() {
        val catalog = TestGlobalCopywriter("en")
        val data =
            MacShelfTestFixtures.history(
                createTextPasteItem(text = "Captured body"),
                MacShelfTestFixtures.files("a.pdf", "b.txt", "c.csv", "d.zip", "e.docx", trees = emptyMap()),
            )
        val fixture = scene(data, catalog, false, 226)
        try {
            await(fixture.scene) { tagged(fixture.scene, "uios.mac-content.body").isNotEmpty() }
            edt {
                assertTrue(tagged(fixture.scene, "uios.mac-content.remainder").isEmpty())
                val speech =
                    tagged(fixture.scene, "mac-b1-test-option")
                        .single()
                        .config[SemanticsProperties.ContentDescription]
                        .joinToString()
                assertTrue(speech.contains("at least 5 known"))
                assertTrue(speech.contains("total and remaining unknown"))
                assertFalse(speech.contains("more"))
                save(fixture.scene, "partial-no-invented-remainder")
            }
        } finally {
            edt { fixture.scene.close() }
            fixture.application.close()
        }
    }

    @Test
    fun windowsLinuxAndOffscreenMacNeverIterateTheNewMetadataAdapter() {
        val reads =
            java.util.concurrent.atomic
                .AtomicInteger()
        val paths =
            object : AbstractList<String>() {
                override val size = 1

                override fun get(index: Int): String {
                    reads.incrementAndGet()
                    error("must not project")
                }
            }
        val files =
            com.destroyedteam.nemessixpaste.paste.item.FilesPasteItem(
                identifiers = emptyList(),
                count = 1,
                hash = "guard",
                size = 8,
                basePath = null,
                relativePathList = paths,
                fileInfoTreeMap = emptyMap(),
            )
        val data = MacShelfTestFixtures.history(createTextPasteItem(text = "Standalone existing text preview"), files)
        for ((target, shown, visible) in listOf(
            Triple("windows", true, true),
            Triple("linux-generic", true, true),
            Triple("macos", false, true),
            Triple("macos", true, false),
        )) {
            val fixture = scene(data, TestGlobalCopywriter("en"), false, 226, target, shown, visible)
            try {
                edt {
                    Snapshot.sendApplyNotifications()
                    repeat(3) { fixture.scene.render(System.nanoTime()).close() }
                    assertTrue(tagged(fixture.scene, "uios.mac-content.files").isEmpty())
                    assertEquals(0, reads.get())
                }
            } finally {
                edt { fixture.scene.close() }
                fixture.application.close()
            }
        }
    }

    private fun scene(
        data: PasteData,
        copywriter: GlobalCopywriter,
        dark: Boolean,
        height: Int,
        runtimeTarget: String = "macos",
        shown: Boolean = true,
        visible: Boolean = true,
    ): SceneFixture {
        val reader = mockk<PasteItemReader> { every { getText(any()) } returns "Existing rich text preview" }
        val services =
            module {
                single<GlobalCopywriter> { copywriter }
                single<PasteItemReader> { reader }
                single<UpdatePasteItemHelper> { mockk(relaxed = true) }
                single<NotificationManager> { mockk(relaxed = true) }
            }
        val colors =
            object : ThemeColor {
                override val name = "fixture"
                override val lightColorScheme = lightColorScheme()
                override val darkColorScheme = darkColorScheme()
            }
        val theme = ThemeState.createThemeState(colors, false, dark, false)
        val scope =
            object : PasteDataScope {
                override val pasteData = data
            }
        val application = koinApplication { modules(services) }
        val scene =
            edt {
                ImageComposeScene(226, height, Density(1f)) {
                    KoinIsolatedContext(application) {
                        CompositionLocalProvider(
                            LocalThemeState provides theme,
                            LocalThemeExtState provides ThemeExt.buildThemeExt(dark),
                            LocalShelfRuntimeTarget provides runtimeTarget,
                        ) {
                            MaterialTheme(colorScheme = theme.colorScheme) {
                                val preview = androidx.compose.runtime.remember { mutableStateOf("") }
                                Box(
                                    Modifier
                                        .size(226.dp, height.dp)
                                        .background(AppUIColors.searchCardBackground)
                                        .testTag("mac-b1-test-option")
                                        .semantics(mergeDescendants = true) {
                                            selected = true
                                            contentDescription =
                                                sidePasteAccessibleTitle(
                                                    data.pasteAppearItem?.getUserEditName() ?: "User title",
                                                    preview.value,
                                                )
                                        },
                                ) {
                                    CompositionLocalProvider(LocalSidePasteAccessiblePreview provides preview) {
                                        with(scope) {
                                            SidePreviewView(false, 0, shown, false, visible)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        return SceneFixture(scene, application)
    }

    private data class SceneFixture(
        val scene: ImageComposeScene,
        val application: org.koin.core.KoinApplication,
    )

    private fun nodes(scene: ImageComposeScene): List<SemanticsNode> {
        fun walk(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::walk)
        return scene.semanticsOwners.flatMap { walk(it.unmergedRootSemanticsNode) }
    }

    private fun tagged(
        scene: ImageComposeScene,
        tag: String,
    ): List<SemanticsNode> = nodes(scene).filter { it.config.getOrNull(SemanticsProperties.TestTag) == tag }

    private fun text(node: SemanticsNode): String =
        node.config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString {
            it.text
        }

    private fun save(
        scene: ImageComposeScene,
        name: String,
    ) {
        val directory = System.getProperty("nemessixpaste.macB1EvidenceDir")?.let(::File) ?: return
        directory.mkdirs()
        scene.render(System.nanoTime()).use { image ->
            image.encodeToData(EncodedImageFormat.PNG)!!.use { File(directory, "$name.png").writeBytes(it.bytes) }
        }
        File(
            directory,
            "$name.semantics.txt",
        ).writeText(nodes(scene).joinToString("\n") { "${it.boundsInRoot}: ${it.config}" })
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
        error("Mac B1 preview did not settle")
    }

    private fun <T> edt(block: () -> T): T {
        if (SwingUtilities.isEventDispatchThread()) return block()
        var result: Result<T>? = null
        SwingUtilities.invokeAndWait { result = runCatching(block) }
        return result!!.getOrThrow()
    }

    private class TestGlobalCopywriter(
        language: String,
    ) : GlobalCopywriter,
        Copywriter by DesktopCopywriter(language) {
        override fun switchLanguage(language: String) = Unit

        override fun getAllLanguages(): List<Language> = emptyList()
    }
}
