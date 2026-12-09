package com.destroyedteam.nemessixpaste.ui

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.navigation
import androidx.navigation.toRoute
import com.destroyedteam.nemessixpaste.platform.Platform
import com.destroyedteam.nemessixpaste.sync.NearbyDeviceManager
import com.destroyedteam.nemessixpaste.sync.SyncManager
import com.destroyedteam.nemessixpaste.ui.base.ShareContentView
import com.destroyedteam.nemessixpaste.ui.devices.DeviceScopeFactory
import com.destroyedteam.nemessixpaste.ui.devices.SyncScopeFactory
import com.destroyedteam.nemessixpaste.ui.devices.TokenView
import com.destroyedteam.nemessixpaste.ui.extension.CliToolContentView
import com.destroyedteam.nemessixpaste.ui.extension.mcp.McpContentView
import com.destroyedteam.nemessixpaste.ui.extension.ocr.OCRContentView
import com.destroyedteam.nemessixpaste.ui.extension.sourcecontrol.SourceControlContentView
import com.destroyedteam.nemessixpaste.ui.management.*
import com.destroyedteam.nemessixpaste.ui.paste.PasteExportContentView
import com.destroyedteam.nemessixpaste.ui.paste.PasteImportContentView
import com.destroyedteam.nemessixpaste.ui.settings.*
import com.destroyedteam.nemessixpaste.ui.settings.StoragePathManager
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

class DesktopScreenProvider(
    private val platform: Platform,
    private val deviceScopeFactory: DeviceScopeFactory,
    private val syncScopeFactory: SyncScopeFactory,
    private val storagePathManager: StoragePathManager,
    private val syncManager: SyncManager,
    private val nearbyDeviceManager: NearbyDeviceManager,
) : ScreenProvider {

    private val navigationEvents = ManagementNavigationQueue()
    private val _navigationEpoch = MutableStateFlow(0L)
    val navigationEpoch = _navigationEpoch.asStateFlow()

    fun openManagement(
        route: Route,
        reveal: () -> Unit,
    ) {
        navigationEvents.enqueue(NavigateAndClearStack(route), reveal)
    }

    fun reopenManagement(reveal: () -> Unit) {
        navigationEvents.enqueue(null, reveal)
    }

    override fun navigate(route: Route) {
        navigationEvents.enqueue(Navigate(route))
    }

    override fun navigateAndClearStack(route: Route) {
        navigationEvents.enqueue(NavigateAndClearStack(route))
    }

    override fun navigateUp() {
        navigationEvents.enqueue(NavigateUp)
    }

    override fun navigateAction(
        event: NavigationEvent,
        navController: NavHostController,
    ) {
        when (event) {
            is Navigate -> {
                navController.navigate(event.route)
            }
            is NavigateAndClearStack -> {
                // A remote pairing reveal is not a new acceptance gesture. Replacing
                // the current entry disposes ManagementPairingPane, which closes its
                // acceptance window just before the peer sends the v3 intent.
                // Keep the mounted pane (and PIN/focus) when it is already selected;
                // the queued reveal still runs, including when the window is hidden.
                if (event.route == PairingCode &&
                    navController.currentBackStackEntry?.destination?.let(::getRouteName) == PairingCode.NAME
                ) {
                    return
                }
                navController.navigate(event.route) {
                    popUpTo(0) {
                        saveState = false
                    }
                    launchSingleTop = true
                    restoreState = false
                }
            }
            is NavigateUp -> {
                navController.navigateUp()
            }
        }
        _navigationEpoch.update { it + 1L }
    }

    @Composable
    override fun screen() {
        val navController = LocalNavHostController.current

        LaunchedEffect(Unit) {
            while (true) {
                try {
                    navigationEvents.dispatchNext(
                        safeRoute = {
                            val entry = navController.currentBackStackEntry
                            val name = entry?.destination?.let(::getRouteName)
                            val category =
                                if (name ==
                                    "management_settings"
                                ) {
                                    entry?.toRoute<ManagementSettings>()?.categoryId
                                } else {
                                    null
                                }
                            ManagementDestination.forRoute(name, category).route()
                        },
                        apply = { navigateAction(it, navController) },
                    )
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    KotlinLogging.logger {}.error(
                        failure,
                    ) { "Management navigation failed; window request not revealed" }
                }
            }
        }

        NavHost(
            navController = navController,
            startDestination = DevicesGraph,
            enterTransition = { EnterTransition.None },
            exitTransition = { ExitTransition.None },
            popEnterTransition = { EnterTransition.None },
            popExitTransition = { ExitTransition.None },
        ) {
            composable<ManagementSettings> { entry ->
                val destination = entry.toRoute<ManagementSettings>()
                val category =
                    SettingsCategory.entries.firstOrNull { it.stableId == destination.categoryId }
                        ?: SettingsCategory.GENERAL
                val row =
                    SettingsRegistry.entries.firstOrNull {
                        it.category == category &&
                            it.focusTarget == destination.focusTarget
                    }
                CompositionLocalProvider(
                    LocalSettingsFocusRequest provides
                        row?.let {
                            SettingsFocusRequest(
                                category.stableId,
                                it.focusTarget,
                                entry.id.hashCode().toLong(),
                                it.contentItemIndex,
                            )
                        },
                ) {
                    if (category == SettingsCategory.SYNC_NETWORK) {
                        DevicesScreen(
                            initialModal = ConnectionsModal.NETWORK_ADVANCED,
                            onModalDismissed = { navigateAndClearStack(Devices) },
                        )
                    } else {
                        SettingsCategoryDetail(target = managementTarget(), category = category)
                    }
                }
            }
            composable<About> { AboutScreen() }
            composable<ChangeLog> { ChangeLogScreen() }
            composable<Licenses> {
                ManagementChildPage(ManagementChildDestination.LICENSES) { ManagementNoticesPane() }
            }
            composable<ServerPlan> {
                ManagementChildPage(ManagementChildDestination.SERVER_PLAN) { ManagementServerPlanPane() }
            }

            navigation<DevicesGraph>(startDestination = Devices) {
                composable<Devices> {
                    DevicesScreen(initialModal = ConnectionsModal.NONE)
                }
                composable<DeviceDetail>(
                    exitTransition = { ExitTransition.None },
                    enterTransition = { EnterTransition.None },
                ) { backStackEntry ->
                    backStackEntry.DeviceDetailScreen()
                }
                composable<NearbyDeviceDetail>(
                    exitTransition = { ExitTransition.None },
                    enterTransition = { EnterTransition.None },
                ) { backStackEntry ->
                    backStackEntry.NearbyDeviceDetailScreen()
                }
            }
            composable<Export> { ExportScreen() }
            navigation<ExtensionGraph>(startDestination = Extension) {
                composable<Extension> { ExtensionScreen() }
                composable<CliTool>(
                    exitTransition = { ExitTransition.None },
                    enterTransition = { EnterTransition.None },
                ) {
                    CliToolScreen()
                }
                composable<MCP>(
                    exitTransition = { ExitTransition.None },
                    enterTransition = { EnterTransition.None },
                ) {
                    McpSettingsScreen()
                }
                composable<OCR>(
                    exitTransition = { ExitTransition.None },
                    enterTransition = { EnterTransition.None },
                ) {
                    OCRSettingsScreen()
                }
                composable<SourceControl>(
                    exitTransition = { ExitTransition.None },
                    enterTransition = { EnterTransition.None },
                ) {
                    SourceControlSettingsScreen()
                }
            }
            composable<Import> { ImportScreen() }
            composable<PairingCode> {
                DevicesScreen(
                    initialModal = ConnectionsModal.ADD_DEVICE,
                    onModalDismissed = { navigateAndClearStack(Devices) },
                )
            }
            composable<Share> { ShareScreen() }
            navigation<SettingsGraph>(startDestination = Settings) {
                composable<Settings> { SettingsScreen() }
                composable<AppearanceSettings>(
                    exitTransition = { ExitTransition.None },
                    enterTransition = { EnterTransition.None },
                ) {
                    AppearanceSettingsScreen()
                }
                composable<PasteboardSettings>(
                    exitTransition = { ExitTransition.None },
                    enterTransition = { EnterTransition.None },
                ) {
                    PasteboardSettingsScreen()
                }
                composable<NetworkSettings>(
                    exitTransition = { ExitTransition.None },
                    enterTransition = { EnterTransition.None },
                ) {
                    DevicesScreen(
                        initialModal = ConnectionsModal.NETWORK_ADVANCED,
                        onModalDismissed = { navigateAndClearStack(Devices) },
                    )
                }
                composable<StorageSettings>(
                    exitTransition = { ExitTransition.None },
                    enterTransition = { EnterTransition.None },
                ) {
                    StorageSettingsScreen()
                }
            }
            composable<ShortcutKeys> { ShortcutKeysScreen() }
        }
    }

    @Composable
    override fun ScreenLayout(
        horizontal: Dp,
        top: Dp,
        bottom: Dp,
        content: @Composable BoxScope.() -> Unit,
    ) {
        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.background)
                    .padding(horizontal = horizontal)
                    .padding(top = top, bottom = bottom),
        ) {
            content()
        }
    }

    @Composable
    private fun AboutScreen() {
        SettingsCategoryDetail(target = managementTarget(), category = SettingsCategory.ABOUT_UPDATE)
    }

    @Composable
    private fun ChangeLogScreen() {
        ManagementChildPage(ManagementChildDestination.CHANGE_LOG) {
            ChangeLogContentView()
        }
    }

    @Composable
    private fun NavBackStackEntry.DeviceDetailScreen() {
        val deviceDetail = toRoute<DeviceDetail>()

        // Observe the collection too: removing a handler must not leave a frozen detail snapshot.
        val devices by syncManager.realTimeSyncRuntimeInfos.collectAsState()
        val syncRuntimeInfo = devices.firstOrNull { it.appInstanceId == deviceDetail.appInstanceId }

        LaunchedEffect(syncRuntimeInfo) {
            if (syncRuntimeInfo == null) {
                navigateAndClearStack(Devices)
            }
        }

        syncRuntimeInfo?.let { currentSyncRuntimeInfo ->
            val scope =
                remember(currentSyncRuntimeInfo) {
                    deviceScopeFactory.createDeviceScope(currentSyncRuntimeInfo)
                }
            scope.ManagementDeviceDetailPane()
        }
    }

    @Composable
    private fun DevicesScreen(
        initialModal: ConnectionsModal = ConnectionsModal.NONE,
        onModalDismissed: (() -> Unit)? = null,
    ) {
        ManagementDevicePane(
            initialModal = initialModal,
            onModalDismissed = onModalDismissed,
        )
    }

    @Composable
    private fun ExportScreen() {
        ManagementChildPage(ManagementChildDestination.EXPORT) {
            CompositionLocalProvider(LocalSmallSettingItemState provides true) {
                PasteExportContentView()
            }
        }
    }

    @Composable
    private fun ExtensionScreen() {
        // Legacy/deep-link Extension entries resolve to the same integration pane, not a second UI.
        SettingsCategoryDetail(target = managementTarget(), category = SettingsCategory.INTEGRATIONS)
    }

    @Composable
    private fun CliToolScreen() {
        ManagementChildPage(ManagementChildDestination.CLI) {
            CliToolContentView()
        }
    }

    @Composable
    private fun McpSettingsScreen() {
        ManagementChildPage(ManagementChildDestination.MCP_SETTINGS) {
            McpContentView()
        }
    }

    @Composable
    private fun OCRSettingsScreen() {
        ManagementChildPage(ManagementChildDestination.OCR_SETTINGS) {
            OCRContentView()
        }
    }

    @Composable
    private fun SourceControlSettingsScreen() {
        ManagementChildPage(ManagementChildDestination.SOURCE_CONTROL) {
            SourceControlContentView()
        }
    }

    @Composable
    private fun ImportScreen() {
        ManagementChildPage(ManagementChildDestination.IMPORT) {
            PasteImportContentView()
        }
    }

    @Composable
    private fun NavBackStackEntry.NearbyDeviceDetailScreen() {
        val nearbyDeviceDetail = toRoute<NearbyDeviceDetail>()

        val nearbySyncInfos by nearbyDeviceManager.nearbySyncInfos.collectAsState()

        val nearbyDeviceInfo =
            nearbySyncInfos.find {
                it.appInfo.appInstanceId == nearbyDeviceDetail.appInstanceId
            }

        val devices by syncManager.realTimeSyncRuntimeInfos.collectAsState()
        val paired = devices.any { it.appInstanceId == nearbyDeviceDetail.appInstanceId }
        LaunchedEffect(nearbyDeviceInfo, paired) {
            // A successful connect removes discovery state. Prefer its paired detail, never race a child redirect.
            if (paired) {
                navigateAndClearStack(DeviceDetail(nearbyDeviceDetail.appInstanceId))
            } else if (nearbyDeviceInfo == null) {
                navigateAndClearStack(Devices)
            }
        }

        nearbyDeviceInfo?.let {
            val scope =
                remember(nearbyDeviceInfo) {
                    syncScopeFactory.createSyncScope(nearbyDeviceInfo)
                }
            scope.ManagementNearbyDetailPane()
        }
    }

    private fun managementTarget(): String =
        when {
            platform.isMacos() -> "macos"
            platform.isWindows() -> "windows"
            else -> "linux-generic"
        }

    @Composable
    private fun ShortcutKeysScreen() {
        SettingsCategoryDetail(target = managementTarget(), category = settingsWorkspaceCategory(ShortcutKeys.NAME)!!)
    }

    @Composable
    private fun SettingsScreen() {
        SettingsCategoryDetail(target = managementTarget(), category = settingsWorkspaceCategory(Settings.NAME)!!)
    }

    @Composable
    private fun AppearanceSettingsScreen() {
        SettingsCategoryDetail(
            target = managementTarget(),
            category = settingsWorkspaceCategory(AppearanceSettings.NAME)!!,
        )
    }

    @Composable
    private fun PasteboardSettingsScreen() {
        SettingsCategoryDetail(
            target = managementTarget(),
            category = settingsWorkspaceCategory(PasteboardSettings.NAME)!!,
        )
    }

    @Composable
    private fun StorageSettingsScreen() {
        SettingsCategoryDetail(
            target = managementTarget(),
            category = settingsWorkspaceCategory(StorageSettings.NAME)!!,
        )
    }

    @Composable
    private fun ShareScreen() {
        ManagementChildPage(ManagementChildDestination.SHARE) {
            ShareContentView()
        }
    }

    @Composable
    fun TokenView() {
        TokenView(IntOffset(0, 0))
    }

    @Composable
    fun DragTargetView() {
        DragTargetContentView()
    }
}
