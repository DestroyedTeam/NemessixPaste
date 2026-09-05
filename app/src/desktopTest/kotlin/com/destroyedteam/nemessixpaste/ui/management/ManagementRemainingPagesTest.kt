package com.destroyedteam.nemessixpaste.ui.management

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import com.destroyedteam.nemessixpaste.app.*
import com.destroyedteam.nemessixpaste.cli.*
import com.destroyedteam.nemessixpaste.config.CommonConfigManager
import com.destroyedteam.nemessixpaste.config.DesktopConfigManager
import com.destroyedteam.nemessixpaste.db.paste.PasteDao
import com.destroyedteam.nemessixpaste.db.sync.SyncState
import com.destroyedteam.nemessixpaste.i18n.*
import com.destroyedteam.nemessixpaste.mcp.McpServer
import com.destroyedteam.nemessixpaste.module.*
import com.destroyedteam.nemessixpaste.module.ocr.DesktopOCRModule
import com.destroyedteam.nemessixpaste.notification.NotificationManager
import com.destroyedteam.nemessixpaste.paste.*
import com.destroyedteam.nemessixpaste.platform.Platform
import com.destroyedteam.nemessixpaste.presist.OneFilePersist
import com.destroyedteam.nemessixpaste.sync.SyncTestFixtures
import com.destroyedteam.nemessixpaste.ui.*
import com.destroyedteam.nemessixpaste.ui.base.UISupport
import com.destroyedteam.nemessixpaste.ui.extension.CliToolContentView
import com.destroyedteam.nemessixpaste.ui.extension.mcp.McpContentView
import com.destroyedteam.nemessixpaste.ui.extension.ocr.OCRContentView
import com.destroyedteam.nemessixpaste.ui.extension.sourcecontrol.SourceControlContentView
import com.destroyedteam.nemessixpaste.ui.paste.*
import com.destroyedteam.nemessixpaste.ui.settings.SettingsCategory
import com.destroyedteam.nemessixpaste.ui.settings.SettingsCategoryDetail
import com.destroyedteam.nemessixpaste.ui.theme.ThemeExt
import com.destroyedteam.nemessixpaste.utils.DesktopLocaleUtils
import io.github.z4kn4fein.semver.Version
import io.mockk.*
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.flow.MutableStateFlow
import okio.Path.Companion.toOkioPath
import okio.Path.Companion.toPath
import org.jetbrains.skia.EncodedImageFormat
import org.koin.compose.KoinIsolatedContext
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import javax.swing.SwingUtilities
import kotlin.test.*

/** Production UI with isolated temporary configuration and mocked external effect boundaries. */
@OptIn(ExperimentalComposeUiApi::class)
class ManagementRemainingPagesTest {
    @Test
    fun everyChildHasANamedParentAndWorksWithoutAnExistingBackStack() {
        Harness().use { h ->
            for (child in ManagementChildDestination.entries) {
                assertEquals(child.parent, ManagementDestination.forRoute(child.route.name))
                assertEquals(child, ManagementChildDestination.forRoute(child.route.name))
                h.scene { ManagementChildPage(child) { Text("Isolated child fixture") } }.use { scene ->
                    h.settle(scene)
                    h.click(scene, "management.back")
                    verify { h.navigation.navigateAndClearStack(child.parent.route()) }
                    assertEquals(
                        1,
                        h.nodes(scene).count {
                            it.config.getOrNull(SemanticsProperties.TestTag) ==
                                "management.title"
                        },
                    )
                }
            }
        }
    }

    @Test
    fun mergedAboutRendersEachSharedResourceOnceWithoutLosingItsAction() {
        Harness().use { h ->
            h.scene(height = 1700) { SettingsCategoryDetail("macos", SettingsCategory.ABOUT_UPDATE) }.use { scene ->
                h.settle(scene)
                for (key in listOf("official_website", "change_log", "feedback", "contact_us")) {
                    assertEquals(
                        1,
                        h.nodes(scene).count { node ->
                            val text = node.config.getOrNull(SemanticsProperties.Text)
                            text?.any { it.text == h.copywriter.getText(key) } == true
                        },
                        key,
                    )
                    assertEquals(
                        managementControlIds("about-update")["settings.row.$key"],
                        managementControlIds("about")["settings.row.$key"],
                    )
                }
                h.click(scene, "control.about-update.119")
                h.click(scene, "control.about-update.120")
                h.click(scene, "control.about-update.121")
                verify(exactly = 2) { h.support.openUrlInBrowser(any()) }
                verify(exactly = 1) { h.support.openEmailClient(any()) }
            }
        }
    }

    @Test
    fun aboutKeepsRealUpdateTutorialSourceLicenseAndDebugCapabilities() {
        Harness().use { h ->
            h.scene { SettingsCategoryDetail("macos", SettingsCategory.ABOUT_UPDATE) }.use { scene ->
                h.settle(scene)
                h.click(scene, "control.about-update.117")
                verify(exactly = 1) { h.updates.tryTriggerUpdate() }
                h.click(scene, "control.about-update.118")
                verify { h.navigation.navigate(ChangeLog) }
                h.scrollTo(scene, "control.about.123")
                h.click(scene, "control.about.123")
                verify { h.support.openNemessixPasteWebInBrowser("tutorial/pasteboard") }
                h.scrollTo(scene, "control.licenses.129")
                h.click(scene, "control.licenses.129")
                verify { h.navigation.navigate(Licenses) }
                h.scrollTo(scene, "control.about.127")
                h.click(scene, "control.about.127")
                verify { h.support.openUrlInBrowser(ManagementSourceUrl) }
                h.scrollTo(scene, "control.about.128")
                repeat(5) { h.click(scene, "control.about.128") }
                assertTrue(h.config.config.value.enableDebugMode)
            }
        }
    }

    @Test
    fun importRequiresAFileKeepsTheRealServiceAndReportsPartialCompletionHonestly() {
        Harness().use { h ->
            h
                .scene {
                    ManagementChildPage(ManagementChildDestination.IMPORT) {
                        PasteImportContentView()
                    }
                }.use { scene ->
                    h.settle(scene)
                    assertNotNull(h.find(scene, "control.import.105")!!.config.getOrNull(SemanticsProperties.Disabled))
                    every { h.chooser.openFileChooserToImport(any(), any(), any()) } answers {
                        secondArg<(() -> Unit)?>()?.invoke()
                    }
                    h.click(scene, "control.import.104")
                    h.settle(scene)
                    verify(exactly = 0) { h.importer.import(any(), any()) }
                    every { h.chooser.openFileChooserToImport(any(), any(), any()) } answers {
                        thirdArg<(Any) -> Unit>().invoke("/isolated-fixture/archive.data".toPath())
                    }
                    h.click(scene, "control.import.104")
                    h.settle(scene)
                    val progress = slot<(Float) -> Unit>()
                    every { h.importer.import(any(), capture(progress)) } just Runs
                    h.click(scene, "control.import.105")
                    h.settle(scene)
                    verify(
                        exactly = 1,
                    ) { h.importFactory.createPasteImportParam("/isolated-fixture/archive.data".toPath()) }
                    assertNotNull(h.find(scene, "control.import.105")!!.config.getOrNull(SemanticsProperties.Disabled))
                    progress.captured(0.99f)
                    h.settle(scene)
                    assertNull(h.find(scene, "import.result"))
                    progress.captured(1f)
                    h.await(scene) { h.find(scene, "import.result") != null }
                    assertTrue(h.text(scene, "import.result").contains("部分"))
                    h.click(scene, "control.import.105")
                    progress.captured(-1f)
                    h.await(scene) { h.text(scene, "import.result").contains(h.copywriter.getText("import_fail")) }
                    verify(exactly = 2) { h.importer.import(any(), any()) }
                }
        }
    }

    @Test
    fun exportPreservesTypesTagsAndSizeAndDoesNotExportAfterPickerCancellation() {
        Harness().use { h ->
            h
                .scene {
                    ManagementChildPage(ManagementChildDestination.EXPORT) {
                        PasteExportContentView()
                    }
                }.use { scene ->
                    h.settle(scene)
                    val typeIds = (106..112).map { "control.export.$it" }
                    typeIds.forEach { h.click(scene, it) }
                    h.settle(scene)
                    h.scrollTo(scene, "control.export.115")
                    assertNotNull(h.find(scene, "control.export.115")!!.config.getOrNull(SemanticsProperties.Disabled))
                    h.click(scene, "control.export.108") // HTML only, preserving the original type identifier.
                    h.scrollTo(scene, "control.export.113")
                    h.click(scene, "control.export.113")
                    h.scrollTo(scene, "control.export.114")
                    h.click(scene, "control.export.114")
                    h.settle(scene)
                    every { h.chooser.openFileChooserToExport(any(), any(), any()) } answers {
                        secondArg<(() -> Unit)?>()?.invoke()
                    }
                    h.scrollTo(scene, "control.export.115")
                    h.click(scene, "control.export.115")
                    h.settle(scene)
                    verify(exactly = 0) { h.exporter.export(any(), any()) }
                    every { h.chooser.openFileChooserToExport(any(), any(), any()) } answers {
                        thirdArg<(Any) -> Unit>().invoke("/isolated-fixture/output".toPath())
                    }
                    h.scrollTo(scene, "control.export.115")
                    h.click(scene, "control.export.115")
                    h.settle(scene)
                    verify(exactly = 1) {
                        h.exportFactory.createPasteExportParam(
                            setOf(PasteType.HTML_TYPE.type.toLong()),
                            true,
                            h.config.config.value.maxSyncFileSize * 1024 * 1024,
                            "/isolated-fixture/output".toPath(),
                        )
                    }
                    verify(exactly = 1) { h.exporter.export(any(), any()) }
                }
        }
    }

    @Test
    fun changelogLoadsOffTheUiThreadAndRetainsExpandCollapse() {
        Harness().use { h ->
            var loadedOffEdt = false
            every { h.changelog.loadEntries() } answers {
                loadedOffEdt = !SwingUtilities.isEventDispatchThread()
                listOf(
                    ChangelogEntry("2.0.0", "2026-09-05", listOf("Newest fixture release")),
                    ChangelogEntry("1.0.0", "2026-09-04", listOf("Older fixture release")),
                )
            }
            h
                .scene {
                    ManagementChildPage(ManagementChildDestination.CHANGE_LOG) {
                        ChangeLogContentView()
                    }
                }.use { scene ->
                    h.await(scene) { h.find(scene, "control.changelog.130") != null }
                    assertTrue(loadedOffEdt)
                    h.click(scene, "control.changelog.130")
                    h.settle(scene)
                    assertTrue(
                        h.nodes(scene).any {
                            it.config.getOrNull(SemanticsProperties.Text)?.any { text ->
                                text.text.contains("Older fixture release")
                            } == true
                        },
                    )
                }
        }
    }

    @Test
    fun mcpControlUpdatesActualConfigurationAndDispatchesOnlyTheSelectedServerAction() {
        Harness().use { h ->
            h.config.updateConfig("enableMcpServer", false)
            h
                .scene {
                    ManagementChildPage(ManagementChildDestination.MCP_SETTINGS) { McpContentView() }
                }.use { scene ->
                    h.settle(scene)
                    h.click(scene, "control.mcp.092")
                    h.await(scene) { h.config.config.value.enableMcpServer }
                    coVerify(exactly = 1) { h.mcp.restart(any()) }
                    h.click(scene, "control.mcp.092")
                    h.await(scene) { !h.config.config.value.enableMcpServer }
                    coVerify(exactly = 1) { h.mcp.stop() }
                }
        }
    }

    @Test
    fun sourceRecoveryKeepsActualExclusionPersistenceAndDoesNotTouchApplications() {
        Harness().use { h ->
            coEvery { h.dao.getDistinctSources() } throws IllegalStateException("isolated failure")
            h
                .scene {
                    ManagementChildPage(ManagementChildDestination.SOURCE_CONTROL) { SourceControlContentView() }
                }.use { scene ->
                    h.await(scene) { h.find(scene, "management.sources.error") != null }
                    assertFalse(h.exclusions.isExcluded("Fixture Editor"))
                    coEvery { h.dao.getDistinctSources() } returns listOf("Fixture Editor")
                    h.click(scene, "management.sources.retry")
                    h.await(scene) { h.find(scene, "source-control.Fixture Editor") != null }
                    h.click(scene, "source-control.Fixture Editor")
                    h.await(scene) { h.exclusions.isExcluded("Fixture Editor") }
                    h.click(scene, "source-control.Fixture Editor")
                    h.await(scene) { !h.exclusions.isExcluded("Fixture Editor") }
                }
        }
    }

    @Test
    fun licenseContentLoadsCompleteResourcesAndKeepsAttribution() {
        val expected = readManagementNotices()
        assertTrue(expected.contains("CrossPaste"))
        assertTrue(expected.contains("GNU AFFERO GENERAL PUBLIC LICENSE"))
        Harness().use { h ->
            h.scene { ManagementNoticesPane() }.use { scene ->
                h.await(scene) { h.find(scene, "licenses.full-text") != null }
                assertEquals(
                    expected,
                    h.edt {
                        h
                            .find(
                                scene,
                                "licenses.full-text",
                            )!!
                            .config[SemanticsProperties.Text]
                            .joinToString("") { it.text }
                    },
                )
            }
        }
    }

    @Test
    fun removalRequiresExplicitConfirmationAndCancellationNeverRemoves() {
        Harness().use { h ->
            var removed = 0
            var cancelled = 0
            h.scene { ManagementRemoveDeviceDialog("Isolated test PC", { cancelled++ }, { removed++ }) }.use { scene ->
                h.settle(scene)
                assertEquals(0, removed)
                h.click(scene, "dialog.cancel")
                assertEquals(1, cancelled)
                assertEquals(0, removed)
                h.click(scene, "dialog.remove")
                assertEquals(1, removed)
                assertTrue(
                    h.edt {
                        h
                            .find(
                                scene,
                                "dialog.title",
                            )!!
                            .config[SemanticsProperties.Text]
                            .first()
                            .text
                            .contains("Isolated test PC")
                    },
                )
            }
        }
    }

    @Test
    fun deviceDetailRetainsRealConnectionStatesAndDispatchesTheSelectedActionOnly() {
        Harness().use { h ->
            for (state in listOf(
                SyncState.CONNECTED,
                SyncState.DISCONNECTED,
                SyncState.CONNECTING,
                SyncState.UNVERIFIED,
                SyncState.INCOMPATIBLE,
            )) {
                val called = mutableListOf<String>()
                val device = SyncTestFixtures.createSyncRuntimeInfo(deviceName = "Fixture PC", connectState = state)
                h
                    .scene {
                        ManagementDeviceDetailContent(
                            device,
                            h.copywriter::getText,
                            { called += "back" },
                            { called += "refresh" },
                            { called += "verify" },
                            { called += "sync" },
                            { called += "edit" },
                            { called += "remove" },
                        )
                    }.use { scene ->
                        h.settle(scene)
                        h.click(scene, "device.sync")
                        assertEquals(listOf("sync"), called)
                        assertNotNull(h.find(scene, "device.connection"))
                        if (state == SyncState.UNVERIFIED) {
                            h.click(scene, "device.connect")
                            assertEquals("verify", called.last())
                        }
                        if (state == SyncState.DISCONNECTED) {
                            h.click(scene, "device.retry")
                            assertEquals("refresh", called.last())
                        }
                        if (state == SyncState.CONNECTING) {
                            assertNotNull(
                                h.find(scene, "device.retry")!!.config.getOrNull(SemanticsProperties.Disabled),
                            )
                        }
                    }
            }
        }
    }

    @Test
    fun capturesProductionAboutAndDeviceDetailInBothThemesAndDoubleText() {
        Harness().use { h ->
            val root =
                generateSequence(File(System.getProperty("user.dir"))) {
                    it.parentFile
                }.first { File(it, ".ui-os").isDirectory }
            val output =
                File(
                    root,
                    ".ui-os/management-extension/runtime-remaining-batch3-${System.currentTimeMillis()}",
                ).apply {
                    mkdirs()
                }
            val host = System.getProperty("os.name")
            val manifest = StringBuilder("Diagnostic production components; not native windows or release evidence.\n")
            manifest.append("Host: $host\n")
            for (dark in listOf(false, true)) {
                for (scale in listOf(1f, 2f)) {
                    for (page in listOf(
                        "about",
                        "device",
                        "import",
                        "export",
                        "changelog",
                        "cli",
                        "mcp",
                        "ocr",
                        "sources",
                    )) {
                        h
                            .scene(dark, scale) {
                                if (page == "about") {
                                    SettingsCategoryDetail("macos", SettingsCategory.ABOUT_UPDATE)
                                } else if (page == "cli") {
                                    ManagementChildPage(ManagementChildDestination.CLI) { CliToolContentView() }
                                } else if (page == "mcp") {
                                    ManagementChildPage(ManagementChildDestination.MCP_SETTINGS) { McpContentView() }
                                } else if (page == "ocr") {
                                    ManagementChildPage(ManagementChildDestination.OCR_SETTINGS) { OCRContentView() }
                                } else if (page == "sources") {
                                    ManagementChildPage(
                                        ManagementChildDestination.SOURCE_CONTROL,
                                    ) { SourceControlContentView() }
                                } else if (page == "import") {
                                    ManagementChildPage(ManagementChildDestination.IMPORT) { PasteImportContentView() }
                                } else if (page == "export") {
                                    ManagementChildPage(ManagementChildDestination.EXPORT) { PasteExportContentView() }
                                } else if (page == "changelog") {
                                    ManagementChildPage(
                                        ManagementChildDestination.CHANGE_LOG,
                                    ) { ChangeLogContentView() }
                                } else {
                                    ManagementDeviceDetailContent(
                                        SyncTestFixtures.createSyncRuntimeInfo(
                                            deviceName = "Fixture PC",
                                            connectState = SyncState.CONNECTED,
                                        ),
                                        h.copywriter::getText,
                                        {},
                                        {},
                                        {},
                                        {},
                                        {},
                                        {},
                                    )
                                }
                            }.use { scene ->
                                h.settle(scene)
                                if (page ==
                                    "sources"
                                ) {
                                    h.await(scene) { h.find(scene, "management.source-list") != null }
                                }
                                if (page == "changelog") h.await(scene) { h.find(scene, "changelog.loading") == null }
                                h.edt {
                                    if (dark) {
                                        h.nodes(scene).forEach { node ->
                                            val layouts = mutableListOf<TextLayoutResult>()
                                            node.config
                                                .getOrNull(
                                                    SemanticsActions.GetTextLayoutResult,
                                                )?.action
                                                ?.invoke(layouts)
                                            layouts.filter { it.layoutInput.text.isNotEmpty() }.forEach { layout ->
                                                assertNotEquals(
                                                    Color.Black,
                                                    layout.layoutInput.style.color,
                                                    "Dark $page has black inherited text: ${layout.layoutInput.text}",
                                                )
                                            }
                                        }
                                    }
                                    val bytes =
                                        scene
                                            .render(
                                                System.nanoTime(),
                                            ).use { it.encodeToData(EncodedImageFormat.PNG)!!.use { it.bytes } }
                                    val name = "$page-${if (dark) "dark" else "light"}-${scale.toInt()}x.png"
                                    File(output, name).writeBytes(bytes)
                                    manifest.append(
                                        "$name ${MessageDigest.getInstance(
                                            "SHA-256",
                                        ).digest(bytes).joinToString("") { "%02x".format(it) }}\n",
                                    )
                                }
                            }
                    }
                }
            }
            File(output, "manifest.txt").writeText(manifest.toString())
            println("Remaining page diagnostics: ${output.absolutePath}")
        }
    }

    private fun ImageComposeScene.use(block: (ImageComposeScene) -> Unit) {
        try {
            block(this)
        } finally {
            if (SwingUtilities.isEventDispatchThread()) close() else SwingUtilities.invokeAndWait { close() }
        }
    }

    private class Harness : AutoCloseable {
        private val directory = Files.createTempDirectory("management-remaining").toFile()
        val config =
            DesktopConfigManager(
                OneFilePersist(File(directory, "config.json").toOkioPath()),
                DesktopLocaleUtils,
            ).also {
                it.updateConfig("language", "zh")
            }
        val copywriter = object : AbstractGlobalCopywriter(config as CommonConfigManager, ::DesktopCopywriter) {}
        val support = mockk<UISupport>(relaxed = true)
        val updates = mockk<AppUpdateService>(relaxed = true)
        val navigation = mockk<NavigationManager>(relaxed = true)
        val chooser = mockk<AppFileChooser>(relaxed = true)
        val importFactory = mockk<PasteImportParamFactory<Any>>(relaxed = true)
        val exportFactory = mockk<PasteExportParamFactory<Any>>(relaxed = true)
        val importer = mockk<PasteImportService>(relaxed = true)
        val exporter = mockk<PasteExportService>(relaxed = true)
        val changelog =
            mockk<ChangelogService> {
                every { loadEntries() } returns listOf(ChangelogEntry("2.0.0", "2026-09-05", listOf("Fixture release")))
            }
        val cli =
            mockk<CliSymlinkService>(relaxed = true) {
                every { state } returns MutableStateFlow(CliSymlinkState.EXTERNALLY_MANAGED)
                every { cliBinaryPath } returns MutableStateFlow("/isolated-fixture/nemessixpaste".toPath())
                coEvery { probeShellAvailability() } returns
                    listOf(ShellAvailability("zsh", "/isolated-fixture/nemessixpaste"))
            }
        val mcp = mockk<McpServer>(relaxed = true)
        val modules =
            mockk<ModuleDownloadManager>(relaxed = true) {
                every { getModuleDownloadState(any()) } answers
                    { MutableStateFlow(ModuleDownloadState(firstArg(), 0, 0, emptyMap())) }
            }
        val ocr = mockk<DesktopOCRModule>(relaxed = true) { every { moduleId } returns "fixture-ocr" }
        val dao = mockk<PasteDao>(relaxed = true) { coEvery { getDistinctSources() } returns listOf("Fixture Editor") }
        val windows =
            mockk<DesktopAppWindowManager>(relaxed = true) {
                every { getRunningAppNames() } returns
                    emptyList()
            }
        val exclusions = DesktopSourceExclusionService(config)
        val updater = mockk<WindowsZipUpdater> { every { channel } returns WindowsUpdateChannel.UNSUPPORTED }

        init {
            every { updates.currentVersion } returns MutableStateFlow(Version.parse("2.0.0"))
        }

        private val application =
            koinApplication {
                modules(
                    module {
                        single { config }
                        single<CommonConfigManager> { config as CommonConfigManager }
                        single<GlobalCopywriter> { copywriter }
                        single { support }
                        single { updates }
                        single { navigation }
                        single { chooser }
                        single { importFactory }
                        single { exportFactory }
                        single { importer }
                        single { exporter }
                        single { changelog }
                        single { updater }
                        single { cli }
                        single { mcp }
                        single { modules }
                        single { ocr }
                        single { dao }
                        single { windows }
                        single { exclusions }
                        single { mockk<Platform>(relaxed = true) }
                        single { mockk<NotificationManager>(relaxed = true) }
                        single { SyncTestFixtures.createAppInfo() }
                        single { mockk<AppUrls>(relaxed = true) }
                    },
                )
            }

        fun scene(
            dark: Boolean = false,
            scale: Float = 1f,
            height: Int = 708,
            content: @Composable () -> Unit,
        ): ImageComposeScene =
            edt {
                ImageComposeScene(828, height, Density(1f, scale)) {
                    KoinIsolatedContext(application) {
                        MaterialTheme(colorScheme = if (dark) darkColorScheme() else lightColorScheme()) {
                            ManagementTheme("macos") {
                                CompositionLocalProvider(LocalThemeExtState provides ThemeExt.buildThemeExt(dark)) {
                                    Box(
                                        Modifier.fillMaxSize().background(LocalManagementPalette.current.window),
                                    ) { content() }
                                }
                            }
                        }
                    }
                }
            }

        fun nodes(scene: ImageComposeScene): List<SemanticsNode> =
            edt {
                fun walk(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::walk)
                scene.semanticsOwners.flatMap { walk(it.unmergedRootSemanticsNode) }
            }

        fun find(
            scene: ImageComposeScene,
            id: String,
        ): SemanticsNode? =
            nodes(scene).firstOrNull {
                it.config.getOrNull(SemanticsProperties.TestTag) ==
                    id
            }

        fun text(
            scene: ImageComposeScene,
            id: String,
        ): String = find(scene, id)?.config?.getOrNull(SemanticsProperties.Text)?.joinToString("") { it.text } ?: ""

        fun click(
            scene: ImageComposeScene,
            id: String,
        ) = edt {
            assertTrue(find(scene, id)!!.config[SemanticsActions.OnClick].action!!.invoke(), id)
        }

        fun settle(scene: ImageComposeScene) = edt { repeat(3) { scene.render(System.nanoTime()).close() } }

        fun scrollTo(
            scene: ImageComposeScene,
            id: String,
        ) {
            val axis =
                nodes(scene).firstOrNull {
                    it.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange) !=
                        null
                }
            if (find(scene, id) == null && axis != null) {
                edt {
                    axis.config
                        .getOrNull(SemanticsActions.ScrollToIndex)
                        ?.action
                        ?.invoke(0)
                }
                repeat(3) {
                    Thread.sleep(16)
                    settle(scene)
                }
            }
            repeat(20) {
                if (find(scene, id) != null) return
                edt {
                    nodes(scene)
                        .first {
                            it.config.getOrNull(SemanticsActions.ScrollBy) != null
                        }.config[SemanticsActions.ScrollBy]
                        .action!!
                        .invoke(0f, 230f)
                }
                // ScrollBy is animated; offscreen scenes need clock frames, not just a coroutine yield.
                repeat(20) {
                    Thread.sleep(16)
                    settle(scene)
                }
            }
            fail(
                "Control not reachable by scrolling: $id; tags=${nodes(
                    scene,
                ).mapNotNull { it.config.getOrNull(SemanticsProperties.TestTag) }}",
            )
        }

        fun await(
            scene: ImageComposeScene,
            condition: () -> Boolean,
        ) {
            repeat(250) {
                settle(scene)
                if (condition()) return
                Thread.sleep(20)
            }
            fail("Production content did not load")
        }

        fun <T> edt(block: () -> T): T {
            if (SwingUtilities.isEventDispatchThread()) return block()
            var result: Result<T>? = null
            SwingUtilities.invokeAndWait { result = runCatching(block) }
            return result!!.getOrThrow()
        }

        override fun close() {
            application.close()
            directory.deleteRecursively()
        }
    }
}
