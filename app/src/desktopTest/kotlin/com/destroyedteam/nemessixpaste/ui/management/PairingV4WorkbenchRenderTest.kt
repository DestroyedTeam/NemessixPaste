package com.destroyedteam.nemessixpaste.ui.management

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.WindowState
import com.destroyedteam.nemessixpaste.app.AppControl
import com.destroyedteam.nemessixpaste.app.AppTokenApi
import com.destroyedteam.nemessixpaste.app.WindowInfo
import com.destroyedteam.nemessixpaste.app.WindowTrigger
import com.destroyedteam.nemessixpaste.config.CommonConfigManager
import com.destroyedteam.nemessixpaste.config.DesktopConfigManager
import com.destroyedteam.nemessixpaste.db.sync.HostInfo
import com.destroyedteam.nemessixpaste.db.sync.SyncRuntimeInfo
import com.destroyedteam.nemessixpaste.db.syncgroup.GroupMemberRecord
import com.destroyedteam.nemessixpaste.db.syncgroup.SyncGroupRecord
import com.destroyedteam.nemessixpaste.dto.sync.SyncInfo
import com.destroyedteam.nemessixpaste.i18n.AbstractGlobalCopywriter
import com.destroyedteam.nemessixpaste.i18n.DesktopCopywriter
import com.destroyedteam.nemessixpaste.i18n.GlobalCopywriter
import com.destroyedteam.nemessixpaste.net.NetworkInterfaceService
import com.destroyedteam.nemessixpaste.net.PasteBonjourService
import com.destroyedteam.nemessixpaste.platform.Platform
import com.destroyedteam.nemessixpaste.presist.OneFilePersist
import com.destroyedteam.nemessixpaste.secure.SecureStorageMode
import com.destroyedteam.nemessixpaste.secure.SecureStorageNotice
import com.destroyedteam.nemessixpaste.secure.SecureStorageStatusRegistry
import com.destroyedteam.nemessixpaste.sync.NearbyDeviceManager
import com.destroyedteam.nemessixpaste.sync.QRCodeGenerator
import com.destroyedteam.nemessixpaste.sync.SyncManager
import com.destroyedteam.nemessixpaste.sync.SyncTestFixtures
import com.destroyedteam.nemessixpaste.syncv4.contracts.PairingV4Beacon
import com.destroyedteam.nemessixpaste.syncv4.discovery.MdnsPairingV4BeaconRegistry
import com.destroyedteam.nemessixpaste.syncv4.group.LegacyBridgePeerView
import com.destroyedteam.nemessixpaste.syncv4.group.LocalV4Identity
import com.destroyedteam.nemessixpaste.syncv4.group.SyncGroupConflictInfo
import com.destroyedteam.nemessixpaste.syncv4.group.SyncGroupService
import com.destroyedteam.nemessixpaste.syncv4.group.SyncGroupStatusSnapshot
import com.destroyedteam.nemessixpaste.syncv4.pairing.PairingV4Coordinator
import com.destroyedteam.nemessixpaste.syncv4.pairing.PairingV4JoinOutcome
import com.destroyedteam.nemessixpaste.syncv4.pairing.PairingV4PendingApproval
import com.destroyedteam.nemessixpaste.syncv4.pairing.PairingV4PendingMergePrompt
import com.destroyedteam.nemessixpaste.syncv4.pairing.PairingV4WorkbenchState
import com.destroyedteam.nemessixpaste.syncv4.routing.ActivePeerChannel
import com.destroyedteam.nemessixpaste.syncv4.routing.LocalRouteTier
import com.destroyedteam.nemessixpaste.syncv4.routing.PeerChannelState
import com.destroyedteam.nemessixpaste.test.IntegrationTest
import com.destroyedteam.nemessixpaste.ui.LocalMainWindowInfoState
import com.destroyedteam.nemessixpaste.ui.LocalThemeExtState
import com.destroyedteam.nemessixpaste.ui.NavigationManager
import com.destroyedteam.nemessixpaste.ui.Route
import com.destroyedteam.nemessixpaste.ui.ScreenProvider
import com.destroyedteam.nemessixpaste.ui.devices.ManualDeviceTarget
import com.destroyedteam.nemessixpaste.ui.devices.PairingV3UiController
import com.destroyedteam.nemessixpaste.ui.devices.SyncScopeFactory
import com.destroyedteam.nemessixpaste.ui.devices.parseManualDeviceInput
import com.destroyedteam.nemessixpaste.ui.theme.LocalSearchShelfReducedMotion
import com.destroyedteam.nemessixpaste.ui.theme.ThemeExt
import com.destroyedteam.nemessixpaste.utils.DesktopLocaleUtils
import com.destroyedteam.nemessixpaste.utils.DeviceUtils
import io.mockk.every
import io.mockk.mockk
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
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * ImageComposeScene render suite for Wave 2B:
 * - Pairing v4 single-page bidirectional workbench across all 10 locales, wide (`960x1000`) &
 *   narrow (`500x900`, `<576dp`), Light & Dark themes, and reduced motion (`true`/`false`).
 * - ManagementDevicePane SyncGroup header, channel/role/quarantined/legacy badges, conflict
 *   resolution banner, 1-click v2->v4 upgrade card, secure-storage banner, and inline nearby connect.
 * - AddDeviceDialog v4 invite / IP:Port / [IPv6]:Port / hostname parser verification.
 */
@IntegrationTest
@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class PairingV4WorkbenchRenderTest {

    @Test
    fun pairingV4WorkbenchRendersAllTenLocalesWideAndNarrowInBothThemesAndReducedMotion() {
        val locales = ALL_TEN_LOCALES
        for (dark in listOf(false, true)) {
            val reducedMotion = dark
            Fixture().use { fixture ->
                // Wide (720x900) and narrow (500x900): clean 2-tab minimal Add Device modal across all 10 locales
                for (width in listOf(720, 500)) {
                    val scene =
                        fixture.scene(
                            pairing = true,
                            width = width,
                            height = 900,
                            dark = dark,
                            reducedMotion = if (width == 720) reducedMotion else !reducedMotion,
                        )
                    try {
                        for (locale in locales) {
                            edt { fixture.copywriter.switchLanguage(locale) }
                            val expectedInviteTab = DesktopCopywriter(locale).getText("add_device_tab_invite")
                            await(scene) { texts(scene).contains(expectedInviteTab) }
                            edt {
                                assertNotNull(findNode(scene, "pairing.v4.tabs"))
                                assertNotNull(findNode(scene, "pairing.v4.tab.show"))
                                assertNotNull(findNode(scene, "pairing.v4.tab.enter"))
                                assertNotNull(findNode(scene, "pairing.v4.pin"))
                                assertNotNull(findNode(scene, "pairing.v4.more-invite-toggle"))
                                // Minimal Add Device flow must NEVER expose engineering clutter
                                assertNull(findNode(scene, "pairing.v4.unattended"))
                                assertNull(findNode(scene, "pairing.v4.unattended-warning"))
                                assertTrue("482 917" in texts(scene))
                                assertNoMissingCopyPlaceholders(scene, "invite-$width/$locale/${themeTag(dark)}")
                                assertNoClippedText(scene, "invite-$width/$locale/${themeTag(dark)}")
                                click(scene, "pairing.v4.tab.enter")
                            }
                            await(scene) { findNode(scene, "pairing.v4.pin-input") != null }
                            edt {
                                assertNotNull(findNode(scene, "pairing.v4.join-btn"))
                                assertNotNull(findNode(scene, "pairing.v4.manual-toggle"))
                                assertNoMissingCopyPlaceholders(scene, "join-$width/$locale/${themeTag(dark)}")
                                assertNoClippedText(scene, "join-$width/$locale/${themeTag(dark)}")
                                click(scene, "pairing.v4.tab.show")
                            }
                            await(scene) { findNode(scene, "pairing.v4.pin") != null }
                        }
                    } finally {
                        edt { scene.close() }
                    }
                }
            }
        }
    }

    @Test
    fun pairingV4WorkbenchInteractiveStatesRenderCleanlyAndRouteInvitePaste() {
        Fixture().use { fixture ->
            val scene =
                fixture.scene(
                    pairing = true,
                    width = 960,
                    height = 1400,
                    dark = false,
                    reducedMotion = true,
                )
            try {
                await(scene) { findNode(scene, "pairing.v4.pin") != null }

                // Expand progressive-disclosure QR / invite code section on Tab 0
                edt { click(scene, "pairing.v4.more-invite-toggle") }
                await(scene) { findNode(scene, "pairing.v4.copy-invite") != null }

                // Window locked + background grace banners
                edt {
                    fixture.coordinator.state.value =
                        fixture.coordinator.state.value.copy(
                            windowLocked = true,
                            inBackgroundGrace = true,
                            graceEndsAtMs = System.currentTimeMillis() + 45_000L,
                        )
                }
                await(scene) {
                    findNode(scene, "pairing.v4.locked") != null &&
                        findNode(scene, "pairing.v4.grace-banner") != null
                }
                edt {
                    assertNotNull(findNode(scene, "pairing.v4.unlock"))
                    assertNoClippedText(scene, "locked-and-grace")
                }

                // Reinstall pending approval (offline existing device)
                val now = System.currentTimeMillis()
                edt {
                    fixture.coordinator.state.value =
                        fixture.coordinator.state.value.copy(
                            windowLocked = false,
                            inBackgroundGrace = false,
                            pendingApproval =
                                PairingV4PendingApproval(
                                    sessionId = "sess-reinstall",
                                    candidateDeviceId = "npd_new_01",
                                    candidateDeviceName = "MacBook Air",
                                    candidatePlatform = "MACOS",
                                    candidateFingerprint = "9F12 A3B4",
                                    requestedRole = "ADMIN",
                                    matchedExistingDeviceId = "npd_old_01",
                                    matchedExistingDeviceName = "MacBook Air (Old)",
                                    matchedExistingOnline = false,
                                    createdAtMs = now,
                                    deadlineMs = now + 60_000L,
                                ),
                        )
                }
                await(scene) { findNode(scene, "pairing.v4.approval-card") != null }
                edt {
                    assertTrue(fixture.copywriter.getText("pairing_v4_reinstall_title") in texts(scene))
                    assertNotNull(findNode(scene, "pairing.v4.approval.replace"))
                    assertNotNull(findNode(scene, "pairing.v4.approval.add-new"))
                }

                // Clone VM protection (online existing device)
                edt {
                    fixture.coordinator.state.value =
                        fixture.coordinator.state.value.copy(
                            pendingApproval =
                                fixture.coordinator.state.value.pendingApproval?.copy(
                                    matchedExistingOnline = true,
                                ),
                        )
                }
                await(scene) { fixture.copywriter.getText("pairing_v4_clone_vm_title") in texts(scene) }
                edt {
                    assertNotNull(findNode(scene, "pairing.v4.approval.add-new"))
                    assertNotNull(findNode(scene, "pairing.v4.approval.replace"))
                }

                // Dual-admin GROUP_MERGE prompt
                edt {
                    fixture.coordinator.state.value =
                        fixture.coordinator.state.value.copy(
                            pendingApproval = null,
                            pendingMerge =
                                PairingV4PendingMergePrompt(
                                    sessionId = "sess-merge",
                                    localGroupId = "grp_local",
                                    localGroupName = "Studio SyncGroup",
                                    localMemberCount = 3,
                                    remoteGroupId = "grp_remote",
                                    remoteGroupName = "Lab SyncGroup",
                                    remoteMemberCount = 2,
                                    peerDeviceId = "npd_peer_02",
                                ),
                        )
                }
                await(scene) { findNode(scene, "pairing.v4.merge-card") != null }
                edt {
                    assertNotNull(findNode(scene, "pairing.v4.merge.keep-local"))
                    assertNotNull(findNode(scene, "pairing.v4.merge.keep-remote"))
                    assertNoClippedText(scene, "merge-card")
                }

                // Clear merge card, switch to Join tab, expand manual entry, and paste npp4:// invite directly into PIN
                edt {
                    fixture.coordinator.state.value =
                        fixture.coordinator.state.value
                            .copy(pendingMerge = null)
                }
                await(scene) { findNode(scene, "pairing.v4.tab.enter") != null }
                edt { click(scene, "pairing.v4.tab.enter") }
                await(scene) { findNode(scene, "pairing.v4.pin-input") != null }
                edt {
                    click(scene, "pairing.v4.manual-toggle")
                }
                await(scene) { findNode(scene, "pairing.v4.manual-input") != null }
                edt {
                    val pinField = requireNotNull(findNode(scene, "pairing.v4.pin-input"))
                    pinField.config[SemanticsActions.SetText].action!!.invoke(
                        AnnotatedString("npp4://v4/sample-signed-token"),
                    )
                }
                await(scene) { fixture.coordinator.lastJoinedInviteUri == "npp4://v4/sample-signed-token" }
                assertEquals("npp4://v4/sample-signed-token", fixture.coordinator.lastJoinedInviteUri)
            } finally {
                edt { scene.close() }
            }
        }
    }

    @Test
    fun managementDevicePaneRendersSyncGroupHeaderBadgesConflictUpgradeAndInlineConnect() {
        try {
            SecureStorageStatusRegistry.report(
                SecureStorageNotice(
                    mode = SecureStorageMode.OS_KEYCHAIN,
                    corruptBackupPath = "/tmp/secure.data.corrupt.1700000000.bak",
                    requiresRecoveryPrompt = true,
                ),
            )
            for (dark in listOf(false, true)) {
                Fixture(bindSyncGroup = true).use { fixture ->
                    // Wide (960x2400) and narrow (500x2600) across all 10 locales so every LazyColumn item renders
                    val testProfiles =
                        listOf(
                            Triple(960, 2400, listOf("en", "zh", "de", "fa", "ja")),
                            Triple(500, 2600, listOf("en", "fr", "es", "ko", "pt", "zh_hant")),
                        )
                    for ((width, height, locales) in testProfiles) {
                        val scene =
                            fixture.scene(
                                pairing = false,
                                width = width,
                                height = height,
                                dark = dark,
                                reducedMotion = dark,
                            )
                        try {
                            for (locale in locales) {
                                edt { fixture.copywriter.switchLanguage(locale) }
                                val expectedTitle = DesktopCopywriter(locale).getText("management_sync_devices")
                                await(scene) { texts(scene).contains(expectedTitle) }
                                edt {
                                    val rendered = texts(scene)
                                    val joined = rendered.joinToString(" ")
                                    assertNotNull(findNode(scene, "management.syncgroup.header"))
                                    assertNotNull(findNode(scene, "devices.sync-toggle"))
                                    assertNotNull(findNode(scene, "devices.add"))
                                    assertNotNull(findNode(scene, "devices.network-advanced"))
                                    assertNotNull(findNode(scene, "management.syncgroup.conflict-banner"))
                                    assertNotNull(findNode(scene, "management.secure-storage.corrupt-banner"))
                                    assertNotNull(findNode(scene, "management.syncgroup.upgrade.legacy-win-01"))
                                    assertNotNull(findNode(scene, "management.nearby.connect.nearby-linux-01"))

                                    // Main rows must NEVER expose raw protocol jargon
                                    assertFalse("TIER_1A" in joined, "Main list leaked TIER_1A ($locale)")
                                    assertFalse("TIER_1B" in joined, "Main list leaked TIER_1B ($locale)")
                                    assertFalse("activeKeyEpoch" in joined, "Main list leaked activeKeyEpoch ($locale)")
                                    assertNull(findNode(scene, "devices.badge.role.npd_peer_01"))
                                    assertNull(findNode(scene, "devices.badge.channel.npd_peer_01"))

                                    val cw = DesktopCopywriter(locale)
                                    assertTrue(
                                        cw.getText("syncgroup_quarantined_badge") in rendered,
                                        "Missing Quarantined status ($locale)",
                                    )
                                    assertTrue(
                                        cw.getText("management_sync_devices_needs_upgrade") in rendered,
                                        "Missing upgrade status ($locale)",
                                    )
                                    assertTrue(
                                        "739 204" in joined,
                                        "Missing upgrade code ($locale)",
                                    )

                                    assertNoMissingCopyPlaceholders(scene, "devices-$width/$locale/${themeTag(dark)}")
                                    assertNoClippedText(scene, "devices-$width/$locale/${themeTag(dark)}")
                                }
                            }
                        } finally {
                            edt { scene.close() }
                        }
                    }
                }
            }
        } finally {
            SecureStorageStatusRegistry.clear()
        }
    }

    @Test
    fun managementDevicePaneLegacyUpgradeDualConfirmFlowCoversInitiatorAndReceiver() {
        // (a) Initiator side: LEGACY_UPGRADE_APPROVAL_REQUIRED keeps user on ManagementDevicePane & shows waiting state
        Fixture(bindSyncGroup = true).use { fixture ->
            fixture.syncGroupService.status.value =
                fixture.syncGroupService.status.value?.copy(
                    legacyPeers =
                        listOf(
                            LegacyBridgePeerView(
                                appInstanceId = "legacy-win-01",
                                deviceName = "Legacy Windows Box",
                                platform = "WINDOWS",
                                migratedToV4 = false,
                                supportsV4Upgrade = true,
                                upgradeVerificationCode = "739204",
                                endpoint = "192.168.1.44:13129",
                                awaitingLocalConfirmation = false,
                            ),
                        ),
                )
            fixture.syncGroupService.nextInitiateLegacyUpgradeResult =
                Result.failure(IllegalStateException("LEGACY_UPGRADE_APPROVAL_REQUIRED"))
            val scene =
                fixture.scene(
                    pairing = false,
                    width = 960,
                    height = 1800,
                    dark = false,
                    reducedMotion = true,
                )
            try {
                await(scene) { findNode(scene, "management.syncgroup.upgrade.action.legacy-win-01") != null }
                edt {
                    assertNull(findNode(scene, "management.syncgroup.upgrade.waiting.legacy-win-01"))
                    assertNull(findNode(scene, "management.syncgroup.upgrade.incoming.legacy-win-01"))
                    click(scene, "management.syncgroup.upgrade.action.legacy-win-01")
                }
                await(scene) { findNode(scene, "management.syncgroup.upgrade.waiting.legacy-win-01") != null }
                assertEquals(listOf("legacy-win-01"), fixture.syncGroupService.initiatedLegacyUpgrades)
                assertTrue(
                    fixture.navigatedRoutes.isEmpty(),
                    "Waiting for peer confirmation must stay on ManagementDevicePane",
                )
                for (locale in ALL_TEN_LOCALES) {
                    edt { fixture.copywriter.switchLanguage(locale) }
                    val expectedWaiting =
                        DesktopCopywriter(locale).getText(
                            "syncgroup_upgrade_v2_waiting_peer",
                            "Legacy Windows Box",
                            "739204",
                        )
                    await(scene) { expectedWaiting in texts(scene) }
                    edt {
                        assertNotNull(findNode(scene, "management.syncgroup.upgrade.waiting.legacy-win-01"))
                        assertNoMissingCopyPlaceholders(scene, "legacy-upgrade-waiting/$locale")
                        assertNoClippedText(scene, "legacy-upgrade-waiting/$locale")
                    }
                }
            } finally {
                edt { scene.close() }
            }
        }

        // (b) Receiver side: awaitingLocalConfirmation highlights card, approves locally, and completes upgrade
        Fixture(bindSyncGroup = true).use { fixture ->
            fixture.syncGroupService.status.value =
                fixture.syncGroupService.status.value?.copy(
                    legacyPeers =
                        listOf(
                            LegacyBridgePeerView(
                                appInstanceId = "legacy-mac-02",
                                deviceName = "Legacy MacBook",
                                platform = "MACOS",
                                migratedToV4 = false,
                                supportsV4Upgrade = true,
                                upgradeVerificationCode = "739204",
                                endpoint = "192.168.1.45:13129",
                                awaitingLocalConfirmation = true,
                            ),
                        ),
                )
            fixture.syncGroupService.nextInitiateLegacyUpgradeResult =
                Result.success(fixture.syncGroupService.sampleSyncGroupRecord())
            val scene =
                fixture.scene(
                    pairing = false,
                    width = 960,
                    height = 1800,
                    dark = false,
                    reducedMotion = true,
                )
            try {
                await(scene) { findNode(scene, "management.syncgroup.upgrade.incoming.legacy-mac-02") != null }
                for (locale in ALL_TEN_LOCALES) {
                    edt { fixture.copywriter.switchLanguage(locale) }
                    val cw = DesktopCopywriter(locale)
                    val expectedIncomingTitle = cw.getText("syncgroup_upgrade_v2_incoming_title", "Legacy MacBook")
                    val expectedIncomingAction = cw.getText("syncgroup_upgrade_v2_incoming_action")
                    await(scene) { expectedIncomingTitle in texts(scene) && expectedIncomingAction in texts(scene) }
                    edt {
                        assertNotNull(findNode(scene, "management.syncgroup.upgrade.incoming.legacy-mac-02"))
                        assertNoMissingCopyPlaceholders(scene, "legacy-upgrade-incoming/$locale")
                        assertNoClippedText(scene, "legacy-upgrade-incoming/$locale")
                    }
                }
                edt { click(scene, "management.syncgroup.upgrade.action.legacy-mac-02") }
                await(scene) {
                    "legacy-mac-02" in fixture.syncGroupService.initiatedLegacyUpgrades &&
                        findNode(scene, "management.syncgroup.upgrade.legacy-mac-02") == null
                }
                assertEquals(
                    listOf("legacy-mac-02" to "739204"),
                    fixture.syncGroupService.approvedLegacyUpgrades,
                )
                assertEquals(
                    listOf("legacy-mac-02"),
                    fixture.syncGroupService.initiatedLegacyUpgrades,
                )
                assertTrue(
                    fixture.navigatedRoutes.isEmpty(),
                    "Completing receiver approval must not navigate to PairingCode",
                )
            } finally {
                edt { scene.close() }
            }
        }
    }

    @Test
    fun addDeviceDialogParsesV4InviteIpPortIpv6AndHostnameWithout15CharCap() {
        assertEquals(
            ManualDeviceTarget.SignedInviteUri("npp4://v4/eyJ2Ijo0LCJzaWciOiJhYmMifQ"),
            parseManualDeviceInput("npp4://v4/eyJ2Ijo0LCJzaWciOiJhYmMifQ", "13129"),
        )
        assertEquals(
            ManualDeviceTarget.HostEndpoint("192.168.1.10", 13129, explicitPort = true),
            parseManualDeviceInput("192.168.1.10:13129", "13129"),
        )
        val ipv6WithPort = parseManualDeviceInput("[2001:db8::1]:13129", "13129")
        assertEquals(
            ManualDeviceTarget.HostEndpoint("2001:db8::1", 13129, explicitPort = true),
            ipv6WithPort,
        )
        assertEquals("[2001:db8::1]", (ipv6WithPort as ManualDeviceTarget.HostEndpoint).urlHost())

        assertEquals(
            ManualDeviceTarget.HostEndpoint("2001:db8::1", 13129, explicitPort = false),
            parseManualDeviceInput("2001:db8::1", "13129"),
        )
        assertEquals(
            ManualDeviceTarget.HostEndpoint("studio-workstation.local", 14000, explicitPort = true),
            parseManualDeviceInput("studio-workstation.local:14000", "13129"),
        )
        assertEquals(
            ManualDeviceTarget.HostEndpoint("10.200.0.1", 13129, explicitPort = false),
            parseManualDeviceInput("10.200.0.1", "13129"),
        )

        assertNull(parseManualDeviceInput("", "13129"))
        assertNull(parseManualDeviceInput("npp4://", "13129"))
        assertNull(parseManualDeviceInput("http://192.168.1.10:13129", "13129"))
        assertNull(parseManualDeviceInput("[2001:db8::1]:99999", "13129"))
        assertNull(parseManualDeviceInput("192.168.1.10:0", "13129"))
        assertNull(parseManualDeviceInput("bad host:13129", "13129"))
    }

    @Test
    fun unifiedConnectionsWorkspaceAndDialogsRenderCleanlyAndOptionallyCaptureUiosPngs() {
        val captureDir =
            (System.getenv("NEMESSIX_UIOS_CAPTURE_DIR") ?: System.getProperty("nemessix.uios.captureDir"))
                ?.takeIf { it.isNotBlank() }
                ?.let(::File)
        captureDir?.mkdirs()

        // 1. Unified Sidebar (1 Connections item) + Sync & Devices main pane (Light zh, Dark zh, Light en)
        val profiles =
            listOf(
                Triple("01-sync-devices-wide-light-zh.png", "zh", false),
                Triple("02-sync-devices-wide-dark-zh.png", "zh", true),
                Triple("03-sync-devices-wide-light-en.png", "en", false),
            )
        for ((filename, locale, dark) in profiles) {
            Fixture(bindSyncGroup = true).use { fixture ->
                // Clean normal state (no conflict/legacy/corrupt banners) so screenshot reflects everyday UX
                fixture.syncGroupService.status.value =
                    fixture.syncGroupService.status.value?.copy(
                        compileStatus = "OK",
                        conflict = null,
                        legacyPeers = emptyList(),
                        members =
                            fixture.syncGroupService.status.value
                                ?.members
                                .orEmpty()
                                .filter { it.state != GroupMemberRecord.STATE_QUARANTINED },
                    )
                edt { fixture.copywriter.switchLanguage(locale) }
                val scene = fixture.workspaceScene(width = 1100, height = 740, dark = dark)
                try {
                    val expectedTitle = DesktopCopywriter(locale).getText("management_sync_devices")
                    await(scene) { texts(scene).contains(expectedTitle) }
                    edt {
                        // Left sidebar Connections group must have ONLY ONE item (nav.devices)
                        assertNotNull(findNode(scene, "nav.devices"))
                        assertNull(findNode(scene, "nav.pairing"))
                        assertNull(findNode(scene, "nav.sync-network"))
                        assertNotNull(findNode(scene, "devices.sync-toggle"))
                        assertNotNull(findNode(scene, "devices.add"))
                        assertNotNull(findNode(scene, "devices.network-advanced"))
                        val joined = texts(scene).joinToString(" ")
                        assertFalse("TIER_1A" in joined)
                        assertFalse("TIER_1B" in joined)
                        assertFalse("activeKeyEpoch" in joined)
                        assertNoMissingCopyPlaceholders(scene, filename)
                        assertNoClippedText(scene, filename)
                        if (captureDir != null) {
                            writeScenePng(scene, File(captureDir, filename))
                        }
                    }
                } finally {
                    edt { scene.close() }
                }
            }
        }

        // 2. Minimal + Add Device modal: Tab 0 (Invite) light zh + Tab 1 (Join) dark zh
        Fixture(bindSyncGroup = true).use { fixture ->
            edt { fixture.copywriter.switchLanguage("zh") }
            val inviteScene =
                fixture.scene(
                    pairing = true,
                    width = 520,
                    height = 560,
                    dark = false,
                    reducedMotion = true,
                )
            try {
                await(inviteScene) { findNode(inviteScene, "pairing.v4.pin") != null }
                edt {
                    assertTrue("482 917" in texts(inviteScene))
                    assertNoMissingCopyPlaceholders(inviteScene, "04-add-device-invite-light-zh.png")
                    assertNoClippedText(inviteScene, "04-add-device-invite-light-zh.png")
                    if (captureDir != null) {
                        writeScenePng(inviteScene, File(captureDir, "04-add-device-invite-light-zh.png"))
                    }
                }
            } finally {
                edt { inviteScene.close() }
            }

            val joinScene = fixture.scene(pairing = true, width = 520, height = 560, dark = true, reducedMotion = true)
            try {
                await(joinScene) { findNode(joinScene, "pairing.v4.tab.enter") != null }
                edt { click(joinScene, "pairing.v4.tab.enter") }
                await(joinScene) { findNode(joinScene, "pairing.v4.pin-input") != null }
                edt {
                    assertNotNull(findNode(joinScene, "pairing.v4.join-btn"))
                    assertNotNull(findNode(joinScene, "pairing.v4.manual-toggle"))
                    assertNoMissingCopyPlaceholders(joinScene, "05-add-device-join-dark-zh.png")
                    assertNoClippedText(joinScene, "05-add-device-join-dark-zh.png")
                    if (captureDir != null) {
                        writeScenePng(joinScene, File(captureDir, "05-add-device-join-dark-zh.png"))
                    }
                }
            } finally {
                edt { joinScene.close() }
            }
        }

        // 3. Network & Advanced dialog (Network & Sync tab + Proxy & Diagnostics tab) light zh
        Fixture(bindSyncGroup = true).use { fixture ->
            edt { fixture.copywriter.switchLanguage("zh") }
            val netScene = fixture.networkAdvancedScene(width = 640, height = 620, dark = false)
            try {
                await(netScene) { findNode(netScene, "network-advanced.tab.proxy-diagnostics") != null }
                edt {
                    assertNoMissingCopyPlaceholders(netScene, "06-network-advanced-net-light-zh.png")
                    if (captureDir != null) {
                        writeScenePng(netScene, File(captureDir, "06-network-advanced-net-light-zh.png"))
                    }
                    click(netScene, "network-advanced.tab.proxy-diagnostics")
                }
                await(netScene) { findNode(netScene, "network-advanced.diagnostics-toggle") != null }
                edt { click(netScene, "network-advanced.diagnostics-toggle") }
                await(netScene) { texts(netScene).any { it.contains("192.168.1.20") } }
                edt {
                    assertNoMissingCopyPlaceholders(netScene, "07-network-advanced-diag-light-zh.png")
                    assertNoClippedText(netScene, "07-network-advanced-diag-light-zh.png")
                    if (captureDir != null) {
                        writeScenePng(netScene, File(captureDir, "07-network-advanced-diag-light-zh.png"))
                    }
                }
            } finally {
                edt { netScene.close() }
            }
        }
    }

    @Test
    fun managementDevicePaneFiltersPairedV4MembersFromNearbyList() {
        Fixture(bindSyncGroup = true).use { fixture ->
            fixture.syncGroupService.status.value =
                fixture.syncGroupService.status.value?.let { current ->
                    current.copy(
                        members =
                            current.members.map { member ->
                                if (member.deviceId == "npd_office_03") {
                                    member.copy(legacyAppInstanceId = "paired-legacy-app-01")
                                } else {
                                    member
                                }
                            },
                    )
                }
            fixture.nearbyDevices.value =
                listOf(
                    SyncTestFixtures.createSyncInfo(
                        appInstanceId = "paired-legacy-app-01",
                        deviceId = "dev-paired-legacy-01",
                        deviceName = "Office Linux",
                        hostInfoList = listOf(HostInfo(networkPrefixLength = 24, hostAddress = "192.168.1.33")),
                        port = 13129,
                    ),
                    SyncTestFixtures.createSyncInfo(
                        appInstanceId = "paired-endpoint-app-02",
                        deviceId = "dev-paired-endpoint-02",
                        deviceName = "Render Workstation",
                        hostInfoList = listOf(HostInfo(networkPrefixLength = 24, hostAddress = "192.168.1.20")),
                        port = 13129,
                    ),
                    SyncTestFixtures.createSyncInfo(
                        appInstanceId = "nearby-unpaired-01",
                        deviceId = "dev-nearby-unpaired-01",
                        deviceName = "Unpaired Studio Linux",
                        hostInfoList = listOf(HostInfo(networkPrefixLength = 24, hostAddress = "192.168.1.99")),
                        port = 13129,
                    ),
                )

            val scene =
                fixture.scene(
                    pairing = false,
                    width = 960,
                    height = 2400,
                    dark = false,
                    reducedMotion = true,
                )
            try {
                await(scene) { findNode(scene, "management.nearby.connect.nearby-unpaired-01") != null }
                edt {
                    assertNull(findNode(scene, "management.nearby.connect.paired-legacy-app-01"))
                    assertNull(findNode(scene, "management.nearby.connect.paired-endpoint-app-02"))
                    assertNotNull(findNode(scene, "management.nearby.connect.nearby-unpaired-01"))
                }
            } finally {
                edt { scene.close() }
            }
        }
    }

    @Test
    fun managementDevicePaneFiltersDualNicOfflinePureV4MemberViaMdnsRegistry() {
        Fixture(bindSyncGroup = true).use { fixture ->
            val offlinePureV4Member =
                GroupMemberRecord(
                    groupId = "grp_studio",
                    deviceId = "npd_dualnic_offline_05",
                    legacyAppInstanceId = null,
                    migratedToV4 = true,
                    displayName = "Parallels Windows VM",
                    platform = "WINDOWS",
                    role = GroupMemberRecord.ROLE_MEMBER,
                    state = GroupMemberRecord.STATE_ACTIVE,
                    signPublicKey = ByteArray(32),
                    kxPublicKey = ByteArray(32),
                    addEventId = "ev_05",
                    endorsementsJson = "[]",
                    updatedAt = System.currentTimeMillis(),
                )
            fixture.syncGroupService.status.value =
                fixture.syncGroupService.status.value?.let { current ->
                    current.copy(
                        members = current.members + offlinePureV4Member,
                        activeChannels = current.activeChannels - offlinePureV4Member.deviceId,
                        conflict = null,
                        legacyPeers = emptyList(),
                    )
                }

            val mdnsBeaconRegistry = MdnsPairingV4BeaconRegistry()
            mdnsBeaconRegistry.recordAppInstanceV4Mapping(
                appInstanceId = "paired-dualnic-v4id-app",
                v4DeviceId = offlinePureV4Member.deviceId,
            )
            mdnsBeaconRegistry.recordKnownPeerEndpoint(
                deviceId = offlinePureV4Member.deviceId,
                endpoint = "198.51.100.22:13129",
            )

            fixture.nearbyDevices.value =
                listOf(
                    SyncTestFixtures.createSyncInfo(
                        appInstanceId = "paired-dualnic-v4id-app",
                        deviceId = "dev-dualnic-v4id-01",
                        deviceName = "Parallels Windows VM",
                        hostInfoList = listOf(HostInfo(networkPrefixLength = 24, hostAddress = "192.168.50.10")),
                        port = 13129,
                    ),
                    SyncTestFixtures.createSyncInfo(
                        appInstanceId = "paired-dualnic-nic2-app",
                        deviceId = "dev-dualnic-nic2-02",
                        deviceName = "Parallels Windows VM (NIC2)",
                        hostInfoList = listOf(HostInfo(networkPrefixLength = 24, hostAddress = "198.51.100.22")),
                        port = 13129,
                    ),
                    SyncTestFixtures.createSyncInfo(
                        appInstanceId = "nearby-unpaired-dualnic-01",
                        deviceId = "dev-nearby-unpaired-02",
                        deviceName = "Unpaired Lab Desktop",
                        hostInfoList = listOf(HostInfo(networkPrefixLength = 24, hostAddress = "192.168.1.105")),
                        port = 13129,
                    ),
                )

            val scene =
                fixture.scene(
                    pairing = false,
                    width = 960,
                    height = 2400,
                    dark = false,
                    reducedMotion = true,
                    mdnsBeaconRegistry = mdnsBeaconRegistry,
                )
            try {
                await(scene) { findNode(scene, "management.nearby.connect.nearby-unpaired-dualnic-01") != null }
                edt {
                    assertNull(findNode(scene, "management.nearby.connect.paired-dualnic-v4id-app"))
                    assertNull(findNode(scene, "management.nearby.connect.paired-dualnic-nic2-app"))
                    assertNotNull(findNode(scene, "management.nearby.connect.nearby-unpaired-dualnic-01"))
                }
            } finally {
                edt { scene.close() }
            }
        }
    }

    @Test
    fun managementDevicePaneRevokeFailureRetainsLegacySyncHandlerAndSurfacesError() {
        Fixture(bindSyncGroup = true).use { fixture ->
            val legacyAppId = "legacy-bridge-app-01"
            fixture.syncGroupService.status.value =
                fixture.syncGroupService.status.value?.let { current ->
                    current.copy(
                        members =
                            current.members.map { member ->
                                if (member.deviceId == "npd_office_03") {
                                    member.copy(legacyAppInstanceId = legacyAppId, migratedToV4 = true)
                                } else {
                                    member
                                }
                            },
                        conflict = null,
                        legacyPeers = emptyList(),
                    )
                }
            fixture.runtimeDevices.value =
                listOf(
                    SyncTestFixtures.createConnectedSyncRuntimeInfo(
                        appInstanceId = legacyAppId,
                        hostAddress = "192.168.1.33",
                        port = 13129,
                    ),
                )
            fixture.syncGroupService.nextRevokeMemberResult =
                Result.failure(IllegalStateException("Cannot revoke"))

            val scene =
                fixture.scene(
                    pairing = false,
                    width = 960,
                    height = 2400,
                    dark = false,
                    reducedMotion = true,
                )
            try {
                await(scene) { findNode(scene, "devices.menu.$legacyAppId") != null }
                edt { click(scene, "devices.menu.$legacyAppId") }
                await(scene) { findNode(scene, "devices.menu.$legacyAppId.remove") != null }
                edt { click(scene, "devices.menu.$legacyAppId.remove") }
                await(scene) { findNode(scene, "dialog.remove") != null }
                edt {
                    assertNull(findNode(scene, "dialog.remove-error"))
                    click(scene, "dialog.remove")
                }
                await(scene) { findNode(scene, "dialog.remove-error") != null }
                edt {
                    val dialogError =
                        requireNotNull(findNode(scene, "dialog.remove-error"))
                            .config[SemanticsProperties.Text]
                            .joinToString("") { it.text }
                    assertEquals("Cannot revoke", dialogError)
                    assertNotNull(findNode(scene, "management.dialog"))
                    assertNotNull(findNode(scene, "devices.error"))
                }
                assertEquals(
                    listOf("npd_office_03" to "user_removed"),
                    fixture.syncGroupService.revokedMembers,
                )
                assertTrue(
                    fixture.removedSyncHandlers.isEmpty(),
                    "Revoke failure must retain legacy sync handler",
                )
            } finally {
                edt { scene.close() }
            }
        }
    }

    private class FakePairingV4Coordinator : PairingV4Coordinator {
        var lastJoinedInviteUri: String? = null
        var lastJoinedPin: String? = null

        override val state =
            MutableStateFlow(
                PairingV4WorkbenchState(
                    windowOpen = true,
                    sessionId = "v4-render-session",
                    pin = "482917",
                    inviteUri = "npp4://v4/render-suite-signed-invite",
                    localDeviceId = "npd_local_001",
                    localFingerprint = "A1B2 C3D4",
                    groupId = "grp_studio",
                    groupName = "Studio SyncGroup",
                    groupMemberCount = 3,
                    localEndpoints = listOf("192.168.1.10:13129"),
                    expiresAtMs = System.currentTimeMillis() + 180_000L,
                    discoveredBeacons =
                        listOf(
                            PairingV4Beacon(
                                p4Tag = "deadbeef",
                                deviceName = "Office Linux",
                                deviceId = "npd_office_01",
                                signPubFingerprint = "E5F6 7788",
                                endpoints = listOf("192.168.1.24:13129"),
                                port = 13129,
                                observedAtMs = System.currentTimeMillis(),
                            ),
                        ),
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
        ): PairingV4WorkbenchState {
            val updated =
                state.value.copy(
                    inviteRole = role ?: state.value.inviteRole,
                    unattendedEnabled = unattended ?: state.value.unattendedEnabled,
                )
            state.value = updated
            return updated
        }

        override suspend fun unlockWindow(): PairingV4WorkbenchState {
            val updated = state.value.copy(windowLocked = false)
            state.value = updated
            return updated
        }

        override suspend fun closeWorkbench() {
            state.value = state.value.copy(windowOpen = false)
        }

        override suspend fun joinPeer(
            pin: String?,
            inviteUri: String?,
            targetEndpoint: String?,
            requestedRole: String,
        ): PairingV4JoinOutcome {
            lastJoinedPin = pin
            lastJoinedInviteUri = inviteUri
            return PairingV4JoinOutcome(paired = true, peerDeviceName = "Office Linux", message = "ok")
        }

        override suspend fun resolvePendingApproval(
            sessionId: String,
            approve: Boolean,
            replaceExistingDeviceId: String?,
        ): Result<Unit> {
            state.value = state.value.copy(pendingApproval = null)
            return Result.success(Unit)
        }

        override suspend fun resolvePendingMerge(
            sessionId: String,
            winnerGroupId: String,
        ): Result<Unit> {
            state.value = state.value.copy(pendingMerge = null)
            return Result.success(Unit)
        }
    }

    private class FakeSyncGroupService : SyncGroupService {
        private val now = System.currentTimeMillis()
        private val localMember =
            GroupMemberRecord(
                groupId = "grp_studio",
                deviceId = "npd_local_001",
                displayName = "Studio Mac",
                platform = "MACOS",
                role = GroupMemberRecord.ROLE_ADMIN,
                state = GroupMemberRecord.STATE_ACTIVE,
                signPublicKey = ByteArray(32),
                kxPublicKey = ByteArray(32),
                addEventId = "ev_01",
                endorsementsJson = "[]",
                updatedAt = now,
            )
        private val lanAdminMember =
            GroupMemberRecord(
                groupId = "grp_studio",
                deviceId = "npd_workstation_02",
                displayName = "Render Workstation",
                platform = "WINDOWS",
                role = GroupMemberRecord.ROLE_ADMIN,
                state = GroupMemberRecord.STATE_ACTIVE,
                signPublicKey = ByteArray(32),
                kxPublicKey = ByteArray(32),
                addEventId = "ev_02",
                endorsementsJson = "[]",
                updatedAt = now,
            )
        private val vpnMember =
            GroupMemberRecord(
                groupId = "grp_studio",
                deviceId = "npd_office_03",
                displayName = "Office Linux",
                platform = "LINUX",
                role = GroupMemberRecord.ROLE_MEMBER,
                state = GroupMemberRecord.STATE_ACTIVE,
                signPublicKey = ByteArray(32),
                kxPublicKey = ByteArray(32),
                addEventId = "ev_03",
                endorsementsJson = "[]",
                updatedAt = now,
            )
        private val quarantinedMember =
            GroupMemberRecord(
                groupId = "grp_studio",
                deviceId = "npd_quarantined_04",
                displayName = "Lab Laptop",
                platform = "LINUX",
                role = GroupMemberRecord.ROLE_MEMBER,
                state = GroupMemberRecord.STATE_QUARANTINED,
                signPublicKey = ByteArray(32),
                kxPublicKey = ByteArray(32),
                addEventId = "ev_04",
                endorsementsJson = "[]",
                updatedAt = now,
            )

        override val status =
            MutableStateFlow<SyncGroupStatusSnapshot?>(
                SyncGroupStatusSnapshot(
                    groupId = "grp_studio",
                    groupName = "Studio SyncGroup",
                    localDeviceId = localMember.deviceId,
                    localRole = GroupMemberRecord.ROLE_ADMIN,
                    compileStatus = "CONFLICT_USER_RESOLVE",
                    epoch = 4L,
                    activeKeyEpoch = 3L,
                    activeKeyEventId = "ev_key_3",
                    headHashes = listOf("head_1"),
                    members = listOf(localMember, lanAdminMember, vpnMember, quarantinedMember),
                    activeChannels =
                        mapOf(
                            lanAdminMember.deviceId to
                                ActivePeerChannel(
                                    deviceId = lanAdminMember.deviceId,
                                    state = PeerChannelState.ACTIVE_T1,
                                    tier = LocalRouteTier.TIER_1A,
                                    endpoint = "192.168.1.20:13129",
                                    rttMs = 1.4,
                                    channelGeneration = 2L,
                                    promotedAtMs = now,
                                ),
                            vpnMember.deviceId to
                                ActivePeerChannel(
                                    deviceId = vpnMember.deviceId,
                                    state = PeerChannelState.ACTIVE_T2,
                                    tier = LocalRouteTier.TIER_2,
                                    endpoint = "10.200.0.1:13129",
                                    rttMs = 24.5,
                                    channelGeneration = 1L,
                                    promotedAtMs = now,
                                ),
                        ),
                    conflict =
                        SyncGroupConflictInfo(
                            revokeAByBEventId = "ev_rev_a",
                            revokeBByAEventId = "ev_rev_b",
                            adminADeviceId = localMember.deviceId,
                            adminBDeviceId = lanAdminMember.deviceId,
                        ),
                    legacyPeers =
                        listOf(
                            LegacyBridgePeerView(
                                appInstanceId = "legacy-win-01",
                                deviceName = "Legacy Windows Box",
                                platform = "WINDOWS",
                                migratedToV4 = false,
                                supportsV4Upgrade = true,
                                upgradeVerificationCode = "739 204",
                                endpoint = "192.168.1.44:13129",
                            ),
                        ),
                ),
            )

        override suspend fun ensureInitialized(): SyncGroupRecord = error("Unused in render fixture")

        override suspend fun getLocalIdentity(): LocalV4Identity = error("Unused in render fixture")

        override suspend fun getActiveGroup(): SyncGroupRecord = error("Unused in render fixture")

        override suspend fun getActiveMembers(): List<GroupMemberRecord> = status.value?.members.orEmpty()

        override suspend fun getAllRosterEventsJson(): List<String> = emptyList()

        override suspend fun renameGroup(newName: String): Result<Unit> {
            status.value = status.value?.copy(groupName = newName)
            return Result.success(Unit)
        }

        override suspend fun addOrReplaceMember(
            joinIntentJson: String,
            computedMachineHint: String?,
            replaceDeviceId: String?,
        ): Result<SyncGroupRecord> = Result.failure(UnsupportedOperationException())

        val revokedMembers = mutableListOf<Pair<String, String>>()
        var nextRevokeMemberResult: Result<SyncGroupRecord> =
            Result.failure(UnsupportedOperationException())

        override suspend fun revokeMember(
            targetDeviceId: String,
            reason: String,
        ): Result<SyncGroupRecord> {
            revokedMembers += targetDeviceId to reason
            return nextRevokeMemberResult
        }

        override suspend fun endorseMemberIfNeeded(targetDeviceId: String): Result<Boolean> = Result.success(false)

        override suspend fun ingestRemoteRosterEvents(
            eventsJson: List<String>,
            loserProofsByHash: Map<String, List<String>>,
        ): Result<SyncGroupRecord> = Result.failure(UnsupportedOperationException())

        override suspend fun maybeRunRotationLeaderConvergence(onlineAdminDeviceIds: List<String>): Result<Boolean> =
            Result.success(false)

        override suspend fun resolveTwoAdminConflict(keepDeviceId: String): Result<SyncGroupRecord> {
            status.value = status.value?.copy(compileStatus = "OK", conflict = null)
            return Result.failure(UnsupportedOperationException())
        }

        override suspend fun executeGroupMerge(
            remoteGroupId: String,
            remoteEventsJson: List<String>,
            remoteCoSignerDeviceId: String,
            remoteCoSignerSignPubB64: String,
            remoteCoSignatureB64: String,
            winnerGroupId: String?,
        ): Result<SyncGroupRecord> = Result.failure(UnsupportedOperationException())

        override suspend fun adoptProvisionEnvelope(
            groupName: String,
            eventsJson: List<String>,
            wrappedGskJson: String?,
            groupHintKeyB64: String,
            inviterEndpoints: List<String>,
        ): Result<SyncGroupRecord> = Result.failure(UnsupportedOperationException())

        override suspend fun resolveGskForEnvelope(
            keyEpoch: Long,
            keyEventId: String,
        ): String? = null

        override suspend fun getCurrentActiveGskB64(): String = ""

        override suspend fun getGroupHintKeyB64(): String = ""

        override suspend fun isLegacyMigratedToV4(legacyAppInstanceId: String): Boolean = false

        override suspend fun isLegacyBridgePeer(legacyAppInstanceId: String): Boolean = true

        val initiatedLegacyUpgrades = mutableListOf<String>()
        val approvedLegacyUpgrades = mutableListOf<Pair<String, String>>()
        var nextInitiateLegacyUpgradeResult: Result<SyncGroupRecord> =
            Result.failure(UnsupportedOperationException())

        fun sampleSyncGroupRecord(): SyncGroupRecord =
            SyncGroupRecord(
                groupId = "grp_studio",
                groupName = "Studio SyncGroup",
                localDeviceId = localMember.deviceId,
                epoch = 5L,
                activeKeyEpoch = 4L,
                activeKeyEventId = "ev_key_4",
                headHashesJson = "[\"head_2\"]",
                compileStatus = "OK",
                activeGskEnc = ByteArray(32),
                groupHintKeyEnc = ByteArray(32),
                compiledRosterJson = "{}",
                updatedAt = now,
            )

        override suspend fun confirmLegacyV2ToV4Upgrade(
            legacyAppInstanceId: String,
            peerDeviceId: String,
            joinIntentJson: String,
        ): Result<SyncGroupRecord> = Result.failure(UnsupportedOperationException())

        override suspend fun initiateLegacyV2ToV4Upgrade(legacyAppInstanceId: String): Result<SyncGroupRecord> {
            initiatedLegacyUpgrades += legacyAppInstanceId
            if (nextInitiateLegacyUpgradeResult.isSuccess) {
                status.value =
                    status.value?.copy(
                        legacyPeers =
                            status.value?.legacyPeers.orEmpty().map { peer ->
                                if (peer.appInstanceId == legacyAppInstanceId) {
                                    peer.copy(migratedToV4 = true, awaitingLocalConfirmation = false)
                                } else {
                                    peer
                                }
                            },
                    )
            }
            return nextInitiateLegacyUpgradeResult
        }

        override suspend fun approveLegacyV2ToV4Upgrade(
            legacyAppInstanceId: String,
            verificationCode: String,
        ): Result<Unit> {
            approvedLegacyUpgrades += legacyAppInstanceId to verificationCode
            status.value =
                status.value?.copy(
                    legacyPeers =
                        status.value?.legacyPeers.orEmpty().map { peer ->
                            if (peer.appInstanceId == legacyAppInstanceId) {
                                peer.copy(awaitingLocalConfirmation = false)
                            } else {
                                peer
                            }
                        },
                )
            return Result.success(Unit)
        }

        override fun updateActiveChannel(channel: ActivePeerChannel) {}

        override fun refreshStatusSnapshot() {}
    }

    private class StrictGlobalCopywriter(
        configManager: CommonConfigManager,
    ) : AbstractGlobalCopywriter(configManager, ::DesktopCopywriter) {
        override fun getText(
            id: String,
            vararg args: Any?,
        ): String {
            val localized = copywriter.getText(id, *args)
            if (localized.isNotEmpty()) return localized
            // Every new v4/SyncGroup/3-in-1 key MUST exist in all 10 locales without English fallback.
            if (id.startsWith("pairing_v4_") ||
                id.startsWith("syncgroup_") ||
                id.startsWith("management_sync_devices") ||
                id.startsWith("add_device_") ||
                id.startsWith("network_advanced_") ||
                id == "device_detail_diagnostics_title"
            ) {
                return "[$id]"
            }
            // Match production DesktopGlobalCopywriter fallback for legacy management_* keys.
            val english = enCopywriter.getText(id, *args)
            return english.ifEmpty { "[$id]" }
        }
    }

    private class Fixture(
        bindSyncGroup: Boolean = false,
    ) : AutoCloseable {
        private val directory = Files.createTempDirectory("pairing-v4-render-").toFile()
        val config =
            DesktopConfigManager(OneFilePersist(directory.resolve("config.json").toOkioPath()), DesktopLocaleUtils)
                .also { it.updateConfig("language", "en") }

        @Suppress("UNCHECKED_CAST")
        val copywriter = StrictGlobalCopywriter(config as CommonConfigManager)
        val coordinator = FakePairingV4Coordinator()
        val syncGroupService = FakeSyncGroupService()
        val navigatedRoutes = mutableListOf<Route>()
        val screens: ScreenProvider =
            mockk(relaxed = true) {
                every { navigate(any()) } answers { navigatedRoutes += firstArg<Route>() }
            }
        val runtimeDevices = MutableStateFlow<List<SyncRuntimeInfo>>(emptyList())
        val removedSyncHandlers = mutableListOf<String>()
        val syncManager: SyncManager =
            mockk(relaxed = true) {
                every { realTimeSyncRuntimeInfos } returns runtimeDevices
                every { getSyncHandlers() } returns emptyMap()
                every { removeSyncHandler(any()) } answers { removedSyncHandlers += firstArg<String>() }
            }
        val nearbyDevices =
            MutableStateFlow<List<SyncInfo>>(
                if (bindSyncGroup) {
                    listOf(
                        SyncTestFixtures.createSyncInfo(
                            appInstanceId = "nearby-linux-01",
                            deviceId = "dev-nearby-01",
                            deviceName = "Nearby Ubuntu Desktop",
                        ),
                    )
                } else {
                    emptyList()
                },
            )

        private val application =
            koinApplication {
                modules(
                    module {
                        single<DesktopConfigManager> { config }
                        single<CommonConfigManager> {
                            @Suppress("UNCHECKED_CAST")
                            (config as CommonConfigManager)
                        }
                        single<NetworkInterfaceService> {
                            mockk(relaxed = true) {
                                every { getSortedNetworkInterfaceInfo() } returns emptyList()
                                every { getPreferredNetworkInterface() } returns null
                            }
                        }
                        single<SyncScopeFactory> { mockk(relaxed = true) }
                        single<GlobalCopywriter> { copywriter }
                        single<NavigationManager> { mockk(relaxed = true) }
                        single<ScreenProvider> { screens }
                        single<PairingV4Coordinator> { coordinator }
                        if (bindSyncGroup) {
                            single<SyncGroupService> { syncGroupService }
                        }
                        single<AppControl> {
                            mockk(relaxed = true) {
                                every { isDeviceConnectionEnabled(any()) } returns true
                            }
                        }
                        single<PairingV3UiController> { mockk(relaxed = true) }
                        single<QRCodeGenerator> { mockk(relaxed = true) }
                        single<AppTokenApi> {
                            mockk(relaxed = true) {
                                every { token } returns MutableStateFlow("482917".toCharArray())
                                every { refreshProgress } returns MutableStateFlow(0f)
                            }
                        }
                        single<SyncManager> { syncManager }
                        single<NearbyDeviceManager> {
                            mockk(relaxed = true) {
                                every { nearbySyncInfos } returns nearbyDevices
                                every { searching } returns MutableStateFlow(false)
                            }
                        }
                        single<PasteBonjourService> { mockk(relaxed = true) }
                        single<DeviceUtils> {
                            mockk { every { getDeviceName() } returns "Studio MacBook" }
                        }
                        single { Platform(Platform.MACOS, "aarch64", 64, "test") }
                    },
                )
            }

        fun scene(
            pairing: Boolean,
            width: Int,
            height: Int,
            dark: Boolean,
            reducedMotion: Boolean,
            mdnsBeaconRegistry: MdnsPairingV4BeaconRegistry? = null,
        ): ImageComposeScene =
            edt {
                ImageComposeScene(width, height, Density(1f)) {
                    KoinIsolatedContext(application) {
                        MaterialTheme(colorScheme = if (dark) darkColorScheme() else lightColorScheme()) {
                            ManagementTheme("macos") {
                                CompositionLocalProvider(
                                    LocalMainWindowInfoState provides
                                        WindowInfo(true, WindowState(), WindowTrigger.INIT),
                                    LocalSearchShelfReducedMotion provides reducedMotion,
                                ) {
                                    Box(Modifier.fillMaxSize().background(LocalManagementPalette.current.window)) {
                                        if (pairing) {
                                            ManagementPairingPane()
                                        } else {
                                            ManagementDevicePane(mdnsBeaconRegistry = mdnsBeaconRegistry)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

        fun workspaceScene(
            width: Int,
            height: Int,
            dark: Boolean,
        ): ImageComposeScene =
            edt {
                ImageComposeScene(width, height, Density(1f)) {
                    KoinIsolatedContext(application) {
                        MaterialTheme(colorScheme = if (dark) darkColorScheme() else lightColorScheme()) {
                            ManagementTheme("macos") {
                                CompositionLocalProvider(
                                    LocalMainWindowInfoState provides
                                        WindowInfo(true, WindowState(), WindowTrigger.INIT),
                                    LocalSearchShelfReducedMotion provides true,
                                ) {
                                    Row(Modifier.fillMaxSize().background(LocalManagementPalette.current.window)) {
                                        ManagementSidebar(
                                            selected = ManagementDestination.DEVICES,
                                            text = { copywriter.getText(it) },
                                            onSelect = {},
                                            modifier = Modifier.width(248.dp).fillMaxHeight(),
                                            showSearch = false,
                                        )
                                        Box(Modifier.weight(1f).fillMaxHeight()) {
                                            ManagementDevicePane()
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

        fun networkAdvancedScene(
            width: Int,
            height: Int,
            dark: Boolean,
        ): ImageComposeScene =
            edt {
                ImageComposeScene(width, height, Density(1f)) {
                    KoinIsolatedContext(application) {
                        MaterialTheme(colorScheme = if (dark) darkColorScheme() else lightColorScheme()) {
                            ManagementTheme("macos") {
                                CompositionLocalProvider(
                                    LocalMainWindowInfoState provides
                                        WindowInfo(true, WindowState(), WindowTrigger.INIT),
                                    LocalThemeExtState provides ThemeExt.buildThemeExt(dark),
                                    LocalSearchShelfReducedMotion provides true,
                                ) {
                                    Box(Modifier.fillMaxSize().background(LocalManagementPalette.current.card)) {
                                        ManagementNetworkAdvancedContent()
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
        private val ALL_TEN_LOCALES = listOf("de", "en", "es", "fa", "fr", "ja", "ko", "pt", "zh", "zh_hant")
        private val MISSING_KEY_REGEX = Regex("\\[[a-z0-9_]+]")

        private fun themeTag(dark: Boolean): String = if (dark) "dark" else "light"

        private fun writeScenePng(
            scene: ImageComposeScene,
            file: File,
        ) {
            val bytes = requireNotNull(scene.render().encodeToData(EncodedImageFormat.PNG)).bytes
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeBytes(bytes)
            tmp.renameTo(file)
        }

        private fun <T> edt(block: () -> T): T {
            if (SwingUtilities.isEventDispatchThread()) return block()
            var result: Result<T>? = null
            SwingUtilities.invokeAndWait { result = runCatching(block) }
            return result!!.getOrThrow()
        }

        private fun nodes(scene: ImageComposeScene): List<SemanticsNode> {
            fun walk(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::walk)
            return scene.semanticsOwners.flatMap { walk(it.unmergedRootSemanticsNode) }
        }

        private fun findNode(
            scene: ImageComposeScene,
            tag: String,
        ): SemanticsNode? = nodes(scene).firstOrNull { it.config.getOrNull(SemanticsProperties.TestTag) == tag }

        private fun click(
            scene: ImageComposeScene,
            tag: String,
        ) {
            val target = requireNotNull(findNode(scene, tag)) { "Missing node with testTag=$tag" }
            assertTrue(target.config[SemanticsActions.OnClick].action!!.invoke(), "Click failed on $tag")
        }

        private fun texts(scene: ImageComposeScene): List<String> =
            nodes(scene).flatMap { node ->
                node.config
                    .getOrNull(SemanticsProperties.Text)
                    .orEmpty()
                    .map { it.text }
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
            error("PairingV4/Device pane did not reach expected state within 5 seconds")
        }

        private fun assertNoMissingCopyPlaceholders(
            scene: ImageComposeScene,
            context: String,
        ) {
            texts(scene).forEach { rendered ->
                assertFalse(
                    MISSING_KEY_REGEX.containsMatchIn(rendered),
                    "Missing i18n key placeholder in $context: '$rendered'",
                )
                assertFalse(
                    rendered.contains("%s") || rendered.contains("%d"),
                    "Unformatted placeholder in $context: '$rendered'",
                )
            }
        }

        private fun assertNoClippedText(
            scene: ImageComposeScene,
            context: String,
        ) {
            nodes(scene).forEach { node ->
                node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.let { action ->
                    val layouts = mutableListOf<TextLayoutResult>()
                    action(layouts)
                    layouts.filter { it.layoutInput.text.isNotEmpty() }.forEach { layout ->
                        val clippedLine =
                            (0 until layout.lineCount).any { line ->
                                val lineWidth = layout.getLineRight(line) - layout.getLineLeft(line)
                                lineWidth > layout.size.width + 0.5f ||
                                    layout.isLineEllipsized(line)
                            }
                        assertFalse(
                            layout.didOverflowHeight || clippedLine || layout.multiParagraph.didExceedMaxLines,
                            "Clipped text in $context: '${layout.layoutInput.text.text}'; " +
                                "size=${layout.size}; overflowHeight=${layout.didOverflowHeight}; " +
                                "maxLines=${layout.multiParagraph.didExceedMaxLines}",
                        )
                    }
                }
            }
        }
    }
}
