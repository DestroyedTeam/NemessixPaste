package com.destroyedteam.nemessixpaste.ui.management

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.*
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.semantics.*
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import com.destroyedteam.nemessixpaste.config.CommonConfigManager
import com.destroyedteam.nemessixpaste.config.DesktopConfigManager
import com.destroyedteam.nemessixpaste.i18n.AbstractGlobalCopywriter
import com.destroyedteam.nemessixpaste.i18n.DesktopCopywriter
import com.destroyedteam.nemessixpaste.i18n.GlobalCopywriter
import com.destroyedteam.nemessixpaste.presist.OneFilePersist
import com.destroyedteam.nemessixpaste.ui.*
import com.destroyedteam.nemessixpaste.ui.settings.*
import com.destroyedteam.nemessixpaste.utils.DesktopLocaleUtils
import kotlinx.serialization.json.*
import okio.Path.Companion.toOkioPath
import org.jetbrains.skia.EncodedImageFormat
import org.koin.compose.KoinIsolatedContext
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import javax.swing.SwingUtilities
import kotlin.test.*

/** Actual production pane + translations + temporary config; not a native OS fidelity capture. */
@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class ManagementSettingsRenderTest {
    @Test
    fun appearanceHeightFitsThePreferenceRowAtNormalAndDoubleTextSize() {
        for (scale in listOf(1f, 2f)) {
            for (value in listOf(324, 420)) {
                edt {
                    Scene(
                        ImageComposeScene(420, 140, Density(1f, scale)) {
                            MaterialTheme {
                                ManagementTheme("macos") {
                                    ManagementPreferenceRow(id = "height", label = "Height") {
                                        SearchWindowHeightSlider(value.toFloat(), {}, {})
                                    }
                                }
                            }
                        },
                    ).use { scene ->
                        settle(scene)
                        val number =
                            nodes(scene).single {
                                it.config
                                    .getOrNull(SemanticsProperties.Text)
                                    ?.singleOrNull()
                                    ?.text == value.toString()
                            }
                        assertTrue(number.boundsInRoot.right <= node(scene, "height").boundsInRoot.right - 18f)
                        assertNoClippedText(scene)
                    }
                }
            }
        }
    }

    @Test
    fun productionIntegrationPaneCapturesRealProxyControlsInBothThemes() {
        val repo =
            generateSequence(File(System.getProperty("user.dir"))) { it.parentFile }
                .first { File(it, "app/src/desktopMain").isDirectory }
        val output =
            File(repo, ".ui-os/management-extension/runtime-integrations-batch2-${System.currentTimeMillis()}")
                .apply { mkdirs() }
        val captures = mutableListOf<JsonObject>()
        Fixture().use { fixture ->
            for (dark in listOf(false, true)) {
                fixture.scene(dark = dark, category = SettingsCategory.INTEGRATIONS).use { scene ->
                    edt {
                        settle(scene)
                        assertEquals(
                            1,
                            nodes(scene).count {
                                it.config.getOrNull(SemanticsProperties.TestTag) ==
                                    "management.title"
                            },
                        )
                        assertNotNull(node(scene, "control.extension.083"))
                        val name = if (dark) "integrations-dark.png" else "integrations-light.png"
                        val bytes =
                            scene.render(50_000_000L).use {
                                it.encodeToData(EncodedImageFormat.PNG)!!.use { data ->
                                    data.bytes
                                }
                            }
                        File(output, name).writeBytes(bytes)
                        captures +=
                            buildJsonObject {
                                put("file", name)
                                put("sha256", sha(bytes))
                            }
                    }
                }
            }
        }
        File(output, "diagnostic-manifest.json").writeText(
            Json { prettyPrint = true }.encodeToString(
                JsonObject.serializer(),
                buildJsonObject {
                    put("kind", "diagnostic-production-integration-pane")
                    put("formalCaptureAuthority", false)
                    put("nativeWindowCapture", false)
                    put("appBootstrap", false)
                    put(
                        "fixture",
                        "Real production pane; isolated Koin, real temporary config and translations; " +
                            "fictional loopback proxy, no network/clipboard/system configuration",
                    )
                    put("captures", JsonArray(captures))
                    put(
                        "sourceHashes",
                        buildJsonObject {
                            for (name in listOf(
                                "ManagementIntegrationsPane",
                                "ManagementProxySettings",
                                "ManagementPreferenceControls",
                                "ManagementSettingsPage",
                                "ManagementTheme",
                                "ManagementWorkspace",
                            )) {
                                val path =
                                    "app/src/desktopMain/kotlin/com/destroyedteam/nemessixpaste/" +
                                        "ui/management/$name.kt"
                                put(path, sha(File(repo, path).readBytes()))
                            }
                        },
                    )
                },
            ),
        )
        println("Production integration diagnostics: ${output.absolutePath}")
    }

    @Test
    fun productionGeneralPaneRendersBothThemesCompactAndDoubleTextWithoutClipping() {
        val repo =
            generateSequence(File(System.getProperty("user.dir"))) { it.parentFile }
                .first { File(it, "app/src/desktopMain").isDirectory }
        val output =
            File(repo, ".ui-os/management-extension/runtime-settings-batch2-${System.currentTimeMillis()}")
                .apply { mkdirs() }
        println("Production settings diagnostics: ${output.absolutePath}")
        val records = mutableListOf<JsonObject>()
        val profiles =
            listOf(
                Triple("macos", 1100, 1f),
                Triple("macos", 1100, 2f),
                Triple("macos", 620, 1f),
                Triple("macos", 620, 2f),
                Triple("windows", 1160, 1f),
                Triple("linux-generic", 1080, 1f),
            )
        Fixture().use { fixture ->
            for ((target, width, scale) in profiles) {
                for (dark in listOf(false, true)) {
                    fixture.scene(target, width, scale, dark).use { scene ->
                        edt {
                            settle(scene)
                            val language = node(scene, "control.general.012")
                            val startup = node(scene, "control.general.013")
                            assertEquals(Role.DropdownList, language.config.getOrNull(SemanticsProperties.Role))
                            assertEquals(Role.Switch, startup.config.getOrNull(SemanticsProperties.Role))
                            assertTrue(startup.boundsInRoot.top >= language.boundsInRoot.bottom)
                            assertTrue(startup.boundsInRoot.right <= width)
                            assertTrue(language.boundsInRoot.width >= 250)
                            val name = "$target-general-$width-${scale.toInt()}x-${if (dark) "dark" else "light"}"
                            val image = scene.render(50_000_000L)
                            val bytes =
                                try {
                                    image.encodeToData(EncodedImageFormat.PNG)!!.use { it.bytes }
                                } finally {
                                    image.close()
                                }
                            File(output, "$name.png").writeBytes(bytes)
                            assertNoClippedText(scene)
                            records +=
                                buildJsonObject {
                                    put("file", "$name.png")
                                    put("sha256", sha(bytes))
                                    put("targetProfile", target)
                                    put("hostOS", System.getProperty("os.name"))
                                    put("width", width)
                                    put("height", 708)
                                    put("fontScale", scale)
                                    put("dark", dark)
                                }
                        }
                    }
                }
            }
        }
        val sources =
            listOf(
                "ui/management/ManagementGeneralPane.kt",
                "ui/management/ManagementPreferenceControls.kt",
                "ui/management/ManagementSettingsPage.kt",
                "ui/management/ManagementTheme.kt",
                "ui/management/ManagementWorkspace.kt",
                "ui/settings/SettingsContentView.kt",
            )
        File(output, "diagnostic-manifest.json").writeText(
            Json { prettyPrint = true }.encodeToString(
                JsonObject.serializer(),
                buildJsonObject {
                    put("kind", "diagnostic-production-service-bound-settings-pane")
                    put("formalCaptureAuthority", false)
                    put("nativeWindowCapture", false)
                    put("realUserData", false)
                    put("appBootstrap", false)
                    put(
                        "services",
                        "Real DesktopConfigManager + OneFilePersist in a disposable directory; " +
                            "real translation resources; isolated Koin; no clipboard, hooks, pairing, " +
                            "startup observer or network",
                    )
                    put(
                        "limitations",
                        "Production General SettingsCategoryDetail and sidebar; compact wrapper excludes " +
                            "the management picker; no OS window/titlebar, native font, AT or full navigation parity",
                    )
                    put("captures", JsonArray(records))
                    put(
                        "sources",
                        buildJsonArray {
                            sources.forEach { suffix ->
                                val path = "app/src/desktopMain/kotlin/com/destroyedteam/nemessixpaste/$suffix"
                                add(
                                    buildJsonObject {
                                        put("path", path)
                                        put("sha256", sha(File(repo, path).readBytes()))
                                    },
                                )
                            }
                        },
                    )
                },
            ),
        )
    }

    @Test
    fun focusedStartupSwitchRespondsToKeyboardWithoutMouseAndPersists() {
        Fixture().use { fixture ->
            fixture.scene(focusTarget = "settings.row.launch_at_startup").use { scene ->
                await(scene) {
                    edt {
                        node(scene, "control.general.013").config.getOrNull(SemanticsProperties.Focused) ==
                            true
                    }
                }
                edt {
                    settle(scene)
                    assertTrue(node(scene, "control.general.013").config[SemanticsProperties.Focused])
                    key(scene)
                }
                await(scene) {
                    !fixture.config.config.value.enableAutoStartUp &&
                        !fixture
                            .reload()
                            .config.value.enableAutoStartUp
                }
                edt {
                    assertEquals(
                        ToggleableState.Off,
                        node(scene, "control.general.013").config[SemanticsProperties.ToggleableState],
                    )
                }
                assertFalse(
                    fixture
                        .reload()
                        .config.value.enableAutoStartUp,
                )
            }
        }
    }

    @Test
    fun doubleTextSearchShowsTypedCharactersAndAllSidebarDestinationsRemainVisible() {
        Fixture().use { fixture ->
            fixture.scene(scale = 2f).use { scene ->
                edt {
                    settle(scene)
                    assertTrue(node(scene, "nav.about").boundsInRoot.bottom <= 708)
                    node(scene, "management.search").config[SemanticsActions.SetText].action!!(AnnotatedString("输入测试"))
                    settle(scene)
                    val output =
                        File(requireNotNull(System.getProperty("project.root")), "app/build/reports/management-scenes")
                            .apply { mkdirs() }
                    scene.render(50_000_000L).use { image ->
                        image.encodeToData(EncodedImageFormat.PNG)!!.use {
                            File(output, "search-cjk-2x.png").writeBytes(it.bytes)
                        }
                    }
                    assertNoClippedText(scene)
                    assertTrue(
                        nodes(scene).any { it.config.getOrNull(SemanticsProperties.EditableText)?.text == "输入测试" },
                    )
                }
            }
        }
    }

    @Test
    fun directlyOpenedChildReturnsToNamedIntegrationParentWithoutAnOldBackStack() {
        Fixture().use { fixture ->
            fixture.scene(child = true).use { scene ->
                edt {
                    settle(scene)
                    click(scene, "management.back")
                }
                assertEquals(ManagementDestination.INTEGRATIONS.route(), fixture.navigation.last)
                assertTrue(fixture.navigation.clearedStack)
            }
        }
    }

    @Test
    fun languageMenuUsesRealCatalogAndPersistsSelectedLanguage() {
        Fixture().use { fixture ->
            fixture.scene().use { scene ->
                edt {
                    settle(scene)
                    click(scene, "control.general.012")
                }
                await(scene) {
                    edt {
                        nodes(scene).any {
                            it.config.getOrNull(SemanticsProperties.TestTag) ==
                                "management.language.en"
                        }
                    }
                }
                edt { click(scene, "management.language.en") }
                await(scene) {
                    fixture.config.config.value.language == "en" &&
                        fixture
                            .reload()
                            .config.value.language == "en"
                }
                assertEquals(
                    "en",
                    fixture
                        .reload()
                        .config.value.language,
                )
                edt {
                    assertEquals(
                        "English",
                        node(scene, "control.general.012").config[SemanticsProperties.StateDescription],
                    )
                }
            }
        }
    }

    @Test
    fun integrationRowsNavigateToRealChildRoutesAndDirectModeSaveRemainsReachable() {
        Fixture().use { fixture ->
            fixture.scene(category = SettingsCategory.INTEGRATIONS).use { scene ->
                edt {
                    settle(scene)
                    for (link in managementIntegrationLinks) {
                        click(scene, link.id)
                        assertEquals(link.route, fixture.navigation.last)
                    }
                    click(scene, "control.extension.082")
                    settle(scene)
                    // No-proxy collapses manual fields, not the only commit action.
                    assertNotNull(node(scene, "control.extension.087").config.getOrNull(SemanticsActions.OnClick))
                    click(scene, "control.extension.087")
                }
                await(scene) {
                    !fixture.config.config.value.useManualProxy &&
                        !fixture
                            .reload()
                            .config.value.useManualProxy
                }
                assertFalse(
                    fixture
                        .reload()
                        .config.value.useManualProxy,
                )
            }
        }
    }

    private class Navigation : NavigationManager {
        var last: Route? = null
        var clearedStack = false

        override fun navigate(route: Route) {
            last = route
        }

        override fun navigateAndClearStack(route: Route) {
            last = route
            clearedStack = true
        }

        override fun navigateUp() = error("Unexpected fixture navigation")

        override fun navigateAction(
            event: NavigationEvent,
            navController: NavHostController,
        ) = error("No native host in fixture")
    }

    private class Fixture : AutoCloseable {
        val directory = Files.createTempDirectory("management-settings-render").toFile()
        private val path = directory.resolve("config.json").toOkioPath()
        val config =
            DesktopConfigManager(OneFilePersist(path), DesktopLocaleUtils).also {
                it.updateConfig(
                    listOf("language", "useManualProxy", "proxyHost", "proxyPort"),
                    listOf("zh", true, "127.0.0.1", "7890"),
                )
            }

        @Suppress("UNCHECKED_CAST")
        val copywriter = object : AbstractGlobalCopywriter(config as CommonConfigManager, ::DesktopCopywriter) {}
        val navigation = Navigation()
        private val application =
            koinApplication {
                modules(
                    module {
                        single { config }
                        single<GlobalCopywriter> { copywriter }
                        single<NavigationManager> { navigation }
                    },
                )
            }

        fun reload() = DesktopConfigManager(OneFilePersist(path), DesktopLocaleUtils)

        fun scene(
            target: String = "macos",
            width: Int = 1100,
            scale: Float = 1f,
            dark: Boolean = false,
            category: SettingsCategory = SettingsCategory.GENERAL,
            focusTarget: String? = null,
            child: Boolean = false,
        ): Scene =
            edt {
                Scene(
                    ImageComposeScene(width, 708, Density(1f, scale)) {
                        KoinIsolatedContext(application) {
                            MaterialTheme(colorScheme = if (dark) darkColorScheme() else lightColorScheme()) {
                                ManagementTheme(target) {
                                    Row(Modifier.fillMaxSize().background(LocalManagementPalette.current.window)) {
                                        if (width >= 820) {
                                            ManagementSidebar(
                                                selected =
                                                    if (category ==
                                                        SettingsCategory.GENERAL
                                                    ) {
                                                        ManagementDestination.GENERAL
                                                    } else {
                                                        ManagementDestination.INTEGRATIONS
                                                    },
                                                text = copywriter::getText,
                                                onSelect = {},
                                                modifier =
                                                    Modifier.width(
                                                        managementSidebarWidth(target, scale >= 1.3f).dp,
                                                    ),
                                                search = {
                                                    var query by remember { mutableStateOf(TextFieldValue()) }
                                                    ManagementSearchField(
                                                        query,
                                                        remember {
                                                            FocusRequester()
                                                        },
                                                        copywriter.getText("management_search"),
                                                        { query = it },
                                                        { false },
                                                    )
                                                },
                                            )
                                        }
                                        CompositionLocalProvider(
                                            LocalSettingsFocusRequest provides
                                                focusTarget?.let {
                                                    SettingsFocusRequest(category.stableId, it, 1, 0)
                                                },
                                        ) {
                                            if (child) {
                                                ManagementIntegrationChild(
                                                    "management_child_mcp",
                                                ) { Text("Synthetic child body") }
                                            } else {
                                                SettingsCategoryDetail(target, category)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    },
                )
            }

        override fun close() {
            copywriter.close()
            application.close()
            directory.deleteRecursively()
        }
    }

    private class Scene(
        val delegate: ImageComposeScene,
    ) : AutoCloseable {
        override fun close() = edt { delegate.close() }

        fun render(time: Long) = delegate.render(time)
    }

    companion object {
        private fun <T> edt(block: () -> T): T {
            if (SwingUtilities.isEventDispatchThread()) return block()
            var result: Result<T>? = null
            SwingUtilities.invokeAndWait { result = runCatching(block) }
            return result!!.getOrThrow()
        }

        private fun nodes(scene: Scene): List<SemanticsNode> {
            fun walk(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::walk)
            return scene.delegate.semanticsOwners.flatMap { walk(it.unmergedRootSemanticsNode) }
        }

        private fun node(
            scene: Scene,
            tag: String,
        ) = nodes(scene).single {
            it.config.getOrNull(SemanticsProperties.TestTag) ==
                tag
        }

        private fun click(
            scene: Scene,
            tag: String,
        ) {
            assertTrue(node(scene, tag).config[SemanticsActions.OnClick].action!!.invoke())
        }

        private fun settle(scene: Scene) {
            repeat(3) { scene.render((it + 1) * 16_666_667L).close() }
        }

        private fun key(scene: Scene) {
            for (type in listOf(KeyEventType.KeyDown, KeyEventType.KeyUp)) {
                scene.delegate.sendKeyEvent(KeyEvent(key = Key.Spacebar, type = type))
            }
        }

        private fun await(
            scene: Scene,
            condition: () -> Boolean,
        ) {
            val deadline = System.nanoTime() + 5_000_000_000L
            do {
                edt { settle(scene) }
                if (condition()) {
                    edt { settle(scene) }
                    return
                }
                Thread.sleep(10)
            } while (System.nanoTime() <
                deadline
            )
            fail("Production pane did not reach the expected state within 5 seconds")
        }

        private fun assertNoClippedText(scene: Scene) {
            nodes(scene).forEach { node ->
                node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.let { action ->
                    val layouts = mutableListOf<TextLayoutResult>()
                    action(layouts)
                    layouts.filter { it.layoutInput.text.isNotEmpty() }.forEach {
                        // Compose 1.12 can reserve a paragraph's constraint width while the Text
                        // node wraps to its painted width (78px text / 196px paragraph). Check
                        // actual line extents, ellipsis and height, not that reserved blank area.
                        val clippedLine =
                            (0 until it.lineCount).any { line ->
                                it.getLineLeft(line) < -0.5f ||
                                    it.getLineRight(line) > it.size.width + 0.5f ||
                                    it.isLineEllipsized(line)
                            }
                        val extents =
                            (0 until it.lineCount).map { line ->
                                listOf(
                                    it.getLineLeft(line),
                                    it.getLineRight(line),
                                    it.getLineTop(line),
                                    it.getLineBottom(line),
                                )
                            }
                        assertFalse(
                            it.didOverflowHeight || clippedLine || it.multiParagraph.didExceedMaxLines,
                            "Clipped text: ${it.layoutInput.text.text}; size=${it.size}; " +
                                "paragraph=${it.multiParagraph.width}x${it.multiParagraph.height}; " +
                                "overflowHeight=${it.didOverflowHeight}; " +
                                "maxLines=${it.multiParagraph.didExceedMaxLines}; lines=$extents",
                        )
                    }
                }
            }
        }

        private fun sha(bytes: ByteArray) =
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") {
                "%02x".format(it)
            }
    }
}
