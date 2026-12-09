package com.destroyedteam.nemessixpaste.ui.management

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import androidx.compose.ui.window.WindowState
import com.destroyedteam.nemessixpaste.app.AppTokenApi
import com.destroyedteam.nemessixpaste.app.WindowInfo
import com.destroyedteam.nemessixpaste.app.WindowTrigger
import com.destroyedteam.nemessixpaste.config.CommonConfigManager
import com.destroyedteam.nemessixpaste.config.DesktopConfigManager
import com.destroyedteam.nemessixpaste.db.sync.SyncRuntimeInfo
import com.destroyedteam.nemessixpaste.i18n.AbstractGlobalCopywriter
import com.destroyedteam.nemessixpaste.i18n.DesktopCopywriter
import com.destroyedteam.nemessixpaste.i18n.GlobalCopywriter
import com.destroyedteam.nemessixpaste.net.PasteBonjourService
import com.destroyedteam.nemessixpaste.pairing.v3.PairingSessionState
import com.destroyedteam.nemessixpaste.pairing.v3.PairingSessionUiState
import com.destroyedteam.nemessixpaste.pairing.v3.PakeRole
import com.destroyedteam.nemessixpaste.platform.Platform
import com.destroyedteam.nemessixpaste.presist.OneFilePersist
import com.destroyedteam.nemessixpaste.sync.NearbyDeviceManager
import com.destroyedteam.nemessixpaste.sync.QRCodeGenerator
import com.destroyedteam.nemessixpaste.sync.SyncManager
import com.destroyedteam.nemessixpaste.syncv4.pairing.PairingV4Coordinator
import com.destroyedteam.nemessixpaste.syncv4.pairing.PairingV4JoinOutcome
import com.destroyedteam.nemessixpaste.syncv4.pairing.PairingV4WorkbenchState
import com.destroyedteam.nemessixpaste.test.IntegrationTest
import com.destroyedteam.nemessixpaste.ui.LocalMainWindowInfoState
import com.destroyedteam.nemessixpaste.ui.NavigationManager
import com.destroyedteam.nemessixpaste.ui.ScreenProvider
import com.destroyedteam.nemessixpaste.ui.devices.PairingV3UiController
import com.destroyedteam.nemessixpaste.utils.DesktopLocaleUtils
import com.destroyedteam.nemessixpaste.utils.DeviceUtils
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.flow.MutableStateFlow
import okio.Path.Companion.toOkioPath
import org.jetbrains.skia.EncodedImageFormat
import org.koin.compose.KoinIsolatedContext
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import java.io.File
import java.nio.file.Files
import javax.swing.SwingUtilities
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Real production panes and observable language catalog; all device/network services are fakes. */
@IntegrationTest
@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class ManagementConnectionsLanguageRenderTest {
    @Test
    fun incomingRequestReplacesQrWithReadablePinAndExpiredPinsDisappear() {
        for (dark in listOf(false, true)) {
            Fixture().use { fixture ->
                val scene = fixture.scene(pairing = true, dark = dark)
                try {
                    await(scene) { texts(scene).contains(fixture.copywriter.getText("management_pairing_ready")) }
                    val session =
                        PairingSessionUiState(
                            sessionId = "synthetic-pin-session",
                            role = PakeRole.ACCEPTOR,
                            peerDisplayName = "Test computer",
                            peerAppInstanceId = "synthetic-peer",
                            peerKeyFingerprintDisplay = "TEST:FINGERPRINT",
                            pin = "482691",
                            pinExpiresAt = System.currentTimeMillis() + 60_000,
                            tokenGeneration = 1,
                            state = PairingSessionState.PIN_AVAILABLE,
                            createdAt = System.currentTimeMillis(),
                        )
                    edt { fixture.sessions.value = listOf(session) }
                    await(scene) { "482 691" in texts(scene) }
                    edt {
                        assertTrue(fixture.copywriter.getText("management_pairing_waiting_peer") in texts(scene))
                        assertFalse(fixture.copywriter.getText("management_pairing_scan") in texts(scene))
                        capture(scene, "incoming-pin-${if (dark) "dark" else "light"}")
                        fixture.sessions.value = listOf(session.copy(pinExpiresAt = System.currentTimeMillis() - 1))
                    }
                    await(scene) { fixture.copywriter.getText("management_pairing_pin_expired") in texts(scene) }
                    edt { assertFalse("482 691" in texts(scene), "Never leave an expired PIN looking usable") }
                    verify(exactly = 0) { fixture.controller.openAcceptanceWindow() }
                    verify(exactly = 0) { fixture.controller.renewAcceptanceWindow() }
                } finally {
                    edt { scene.close() }
                }
            }
        }
    }

    @Test
    fun bothPanesSwitchLanguageWithoutRecreatingTheSceneInBothThemes() {
        for (pairing in listOf(false, true)) {
            for (dark in listOf(false, true)) {
                Fixture().use { fixture ->
                    val scene = fixture.scene(pairing, dark)
                    try {
                        for (language in listOf("en", "zh", "en")) {
                            edt { fixture.copywriter.switchLanguage(language) }
                            val title =
                                DesktopCopywriter(
                                    language,
                                ).getText(if (pairing) "management_pairing" else "management_sync_devices")
                            await(scene) { texts(scene).contains(title) }
                            edt {
                                val rendered = texts(scene)
                                val primary =
                                    if (pairing) "management_pairing_ready" else "management_sync_devices_empty_title"
                                assertTrue(rendered.contains(fixture.copywriter.getText(primary)), rendered.toString())
                                if (language == "en") {
                                    assertFalse(
                                        Regex("\\p{IsHan}").containsMatchIn(rendered.joinToString()),
                                        rendered.toString(),
                                    )
                                }
                                assertEquals(language, fixture.config.getCurrentConfig().language)
                                capture(
                                    scene,
                                    listOf(
                                        if (pairing) "pairing" else "devices",
                                        language,
                                        if (dark) "dark" else "light",
                                    ).joinToString("-"),
                                )
                            }
                        }
                        verify(exactly = 0) { fixture.controller.openAcceptanceWindow() }
                        verify(exactly = 0) { fixture.controller.renewAcceptanceWindow() }
                    } finally {
                        edt { scene.close() }
                    }
                }
            }
        }
    }

    @Test
    fun pairingV4WorkbenchSwitchesLanguageInBothThemesWithoutRecreatingScene() {
        for (dark in listOf(false, true)) {
            Fixture(bindPairingV4 = true).use { fixture ->
                val scene = fixture.scene(pairing = true, dark = dark)
                try {
                    for (language in listOf("en", "zh", "en")) {
                        edt { fixture.copywriter.switchLanguage(language) }
                        val expectedInviteTab = DesktopCopywriter(language).getText("add_device_tab_invite")
                        await(scene) { texts(scene).contains(expectedInviteTab) }
                        edt {
                            val rendered = texts(scene)
                            assertTrue("482 917" in rendered, rendered.toString())
                            assertTrue(
                                rendered.contains(fixture.copywriter.getText("add_device_tab_join")),
                                rendered.toString(),
                            )
                            if (language == "en") {
                                assertFalse(
                                    Regex("\\p{IsHan}").containsMatchIn(rendered.joinToString()),
                                    rendered.toString(),
                                )
                            }
                            assertEquals(language, fixture.config.getCurrentConfig().language)
                            capture(
                                scene,
                                "pairing-v4-$language-${if (dark) "dark" else "light"}",
                            )
                        }
                    }
                } finally {
                    edt { scene.close() }
                }
            }
        }
    }

    @Test
    fun changingLanguageDoesNotClearAnExistingPairingLock() {
        Fixture().use { fixture ->
            fixture.locked.value = true
            val scene = fixture.scene(pairing = true, dark = false)
            try {
                for (language in listOf("zh", "en")) {
                    edt { fixture.copywriter.switchLanguage(language) }
                    await(scene) { texts(scene).contains(fixture.copywriter.getText("management_pairing_locked")) }
                    assertTrue(fixture.locked.value)
                    verify(exactly = 0) { fixture.controller.openAcceptanceWindow() }
                }
            } finally {
                edt { scene.close() }
            }
        }
    }

    private class FakeV4Coordinator : PairingV4Coordinator {
        override val state =
            MutableStateFlow(
                PairingV4WorkbenchState(
                    windowOpen = true,
                    sessionId = "v4-lang-session",
                    pin = "482917",
                    inviteUri = "npp4://v4/lang-test-token",
                    localDeviceId = "npd_local_001",
                    localFingerprint = "ABCD 1234",
                    groupId = "grp_studio",
                    groupName = "Studio SyncGroup",
                    groupMemberCount = 2,
                    localEndpoints = listOf("192.168.1.10:13129"),
                    expiresAtMs = System.currentTimeMillis() + 180_000L,
                ),
            )

        override suspend fun openWorkbench(
            role: String,
            unattended: Boolean,
        ): PairingV4WorkbenchState = state.value

        override suspend fun enterBackgroundGrace() {}

        override suspend fun resumeForeground() {}

        override suspend fun refreshCode(
            role: String?,
            unattended: Boolean?,
        ): PairingV4WorkbenchState = state.value

        override suspend fun unlockWindow(): PairingV4WorkbenchState = state.value

        override suspend fun closeWorkbench() {}

        override suspend fun joinPeer(
            pin: String?,
            inviteUri: String?,
            targetEndpoint: String?,
            requestedRole: String,
        ): PairingV4JoinOutcome = PairingV4JoinOutcome(paired = true, message = "ok")

        override suspend fun resolvePendingApproval(
            sessionId: String,
            approve: Boolean,
            replaceExistingDeviceId: String?,
        ): Result<Unit> = Result.success(Unit)

        override suspend fun resolvePendingMerge(
            sessionId: String,
            winnerGroupId: String,
        ): Result<Unit> = Result.success(Unit)
    }

    private class Fixture(
        bindPairingV4: Boolean = false,
    ) : AutoCloseable {
        private val directory = Files.createTempDirectory("connections-language-").toFile()
        val config =
            DesktopConfigManager(OneFilePersist(directory.resolve("config.json").toOkioPath()), DesktopLocaleUtils)
                .also { it.updateConfig("language", "en") }

        @Suppress("UNCHECKED_CAST")
        val copywriter = object : AbstractGlobalCopywriter(config as CommonConfigManager, ::DesktopCopywriter) {}
        val locked = MutableStateFlow(false)
        val sessions = MutableStateFlow(emptyList<PairingSessionUiState>())
        val controller =
            mockk<PairingV3UiController>(relaxed = true) {
                every { sessions } returns this@Fixture.sessions
                every { acceptanceOpenUntil } returns MutableStateFlow(0L)
                every { acceptanceLocked } returns locked
            }
        private val application =
            koinApplication {
                modules(
                    module {
                        single<CommonConfigManager> {
                            @Suppress("UNCHECKED_CAST")
                            (config as CommonConfigManager)
                        }
                        single<GlobalCopywriter> { copywriter }
                        single<NavigationManager> { mockk(relaxed = true) }
                        single<ScreenProvider> { mockk(relaxed = true) }
                        single<PairingV3UiController> { controller }
                        if (bindPairingV4) {
                            single<PairingV4Coordinator> { FakeV4Coordinator() }
                        }
                        single<QRCodeGenerator> { mockk(relaxed = true) }
                        single<AppTokenApi> {
                            mockk(relaxed = true) {
                                every { token } returns MutableStateFlow("123456".toCharArray())
                                every { refreshProgress } returns MutableStateFlow(0f)
                            }
                        }
                        single<SyncManager> {
                            mockk(relaxed = true) {
                                every { realTimeSyncRuntimeInfos } returns
                                    MutableStateFlow(emptyList<SyncRuntimeInfo>())
                            }
                        }
                        single<NearbyDeviceManager> {
                            mockk(relaxed = true) {
                                every { nearbySyncInfos } returns MutableStateFlow(emptyList())
                                every { searching } returns MutableStateFlow(false)
                            }
                        }
                        single<PasteBonjourService> { mockk(relaxed = true) }
                        single<DeviceUtils> {
                            mockk { every { getDeviceName() } throws IllegalStateException("Synthetic lookup failure") }
                        }
                        single { Platform(Platform.MACOS, "aarch64", 64, "test") }
                    },
                )
            }

        fun scene(
            pairing: Boolean,
            dark: Boolean,
        ): ImageComposeScene =
            edt {
                ImageComposeScene(960, 1120, Density(1f)) {
                    KoinIsolatedContext(application) {
                        MaterialTheme(colorScheme = if (dark) darkColorScheme() else lightColorScheme()) {
                            ManagementTheme("macos") {
                                CompositionLocalProvider(
                                    LocalMainWindowInfoState provides
                                        WindowInfo(true, WindowState(), WindowTrigger.INIT),
                                ) {
                                    Box(Modifier.fillMaxSize().background(LocalManagementPalette.current.window)) {
                                        if (pairing) ManagementPairingPane() else ManagementDevicePane()
                                    }
                                }
                            }
                        }
                    }
                }
            }

        override fun close() {
            application.close()
            directory.deleteRecursively()
        }
    }

    companion object {
        private fun <T> edt(block: () -> T): T {
            if (SwingUtilities.isEventDispatchThread()) return block()
            var result: Result<T>? = null
            SwingUtilities.invokeAndWait { result = runCatching(block) }
            return result!!.getOrThrow()
        }

        private fun texts(scene: ImageComposeScene): List<String> {
            fun walk(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::walk)
            return scene.semanticsOwners
                .flatMap { walk(it.unmergedRootSemanticsNode) }
                .flatMap {
                    it.config
                        .getOrNull(SemanticsProperties.Text)
                        .orEmpty()
                        .map { text -> text.text }
                }
        }

        private fun await(
            scene: ImageComposeScene,
            condition: () -> Boolean,
        ) {
            val deadline = System.nanoTime() + 5_000_000_000L
            do {
                val reached =
                    edt {
                        Snapshot.sendApplyNotifications()
                        repeat(3) { scene.render(System.nanoTime()).close() }
                        condition()
                    }
                if (reached) return
                Thread.sleep(10)
            } while (System.nanoTime() < deadline)
            error("Production connection pane did not follow the selected language")
        }

        private fun capture(
            scene: ImageComposeScene,
            name: String,
        ) {
            val root =
                generateSequence(File(System.getProperty("user.dir"))) { it.parentFile }
                    .first { File(it, "app/src/desktopMain").isDirectory }
            val output = File(root, "app/build/reports/management-scenes").apply { mkdirs() }
            scene.render(System.nanoTime()).use { image ->
                image.encodeToData(EncodedImageFormat.PNG)!!.use { data ->
                    File(output, "connections-$name.png").writeBytes(data.bytes)
                }
            }
        }
    }
}
