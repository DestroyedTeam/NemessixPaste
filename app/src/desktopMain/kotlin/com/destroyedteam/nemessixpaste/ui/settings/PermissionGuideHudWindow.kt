package com.destroyedteam.nemessixpaste.ui.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.window.WindowDraggableArea
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.WindowState
import com.composables.icons.materialsymbols.MaterialSymbols
import com.composables.icons.materialsymbols.rounded.Check
import com.composables.icons.materialsymbols.rounded.Chevron_right
import com.composables.icons.materialsymbols.rounded.Close
import com.composables.icons.materialsymbols.rounded.Drag_indicator
import com.composables.icons.materialsymbols.rounded.Info
import com.destroyedteam.nemessixpaste.app.AppRestartService
import com.destroyedteam.nemessixpaste.app.DesktopAppLaunchState
import com.destroyedteam.nemessixpaste.app.DesktopAppWindowManager
import com.destroyedteam.nemessixpaste.app.DesktopAppWindowManager.PermissionGuideStep
import com.destroyedteam.nemessixpaste.app.ExitMode
import com.destroyedteam.nemessixpaste.app.usableScreenBounds
import com.destroyedteam.nemessixpaste.config.DesktopConfigManager
import com.destroyedteam.nemessixpaste.i18n.GlobalCopywriter
import com.destroyedteam.nemessixpaste.platform.macos.MacAppUtils
import com.destroyedteam.nemessixpaste.platform.macos.MacScreenRect
import com.destroyedteam.nemessixpaste.platform.macos.MacosPermissionGuide
import com.destroyedteam.nemessixpaste.platform.macos.MacosPermissionSnapshot
import com.destroyedteam.nemessixpaste.ui.DesktopContext.BubbleWindowContext
import com.destroyedteam.nemessixpaste.ui.LocalExitApplication
import com.destroyedteam.nemessixpaste.ui.LocalThemeState
import com.destroyedteam.nemessixpaste.ui.base.UISupport
import com.destroyedteam.nemessixpaste.utils.ioDispatcher
import com.sun.jna.Pointer
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import org.koin.compose.koinInject
import java.awt.GraphicsEnvironment
import java.awt.Insets
import java.awt.Rectangle
import java.awt.Toolkit
import kotlin.math.abs
import kotlin.time.Duration.Companion.milliseconds

internal val PERMISSION_GUIDE_HUD_SIZE = DpSize(width = 716.dp, height = 216.dp)
private val PERMISSION_GUIDE_HUD_GAP = 12.dp
private val PERMISSION_GUIDE_HUD_EDGE_MARGIN = 16.dp
private val PERMISSION_GUIDE_HUD_FALLBACK_BOTTOM_MARGIN = 28.dp
private val HudGrantedAccent = Color(0xFF16A34A)

/**
 * Resolves which permission step the live floating companion HUD should focus on.
 *
 * When the user finishes Step 1 (`System & App Protection Override` / `Accessibility`) inside
 * System Settings while Step 2 (`Input Monitoring`) is still pending, this automatically advances
 * the guide to Step 2 so the next deep-link button is immediately ready underneath System Settings.
 */
internal fun resolveEffectivePermissionGuideStep(
    requestedStep: PermissionGuideStep,
    snapshot: MacosPermissionSnapshot,
): PermissionGuideStep =
    when {
        snapshot.allGranted -> requestedStep
        requestedStep == PermissionGuideStep.APP_CONTROL &&
            snapshot.appControlGranted &&
            !snapshot.inputMonitoringGranted -> PermissionGuideStep.INPUT_MONITORING
        requestedStep == PermissionGuideStep.INPUT_MONITORING &&
            !snapshot.appControlGranted &&
            snapshot.inputMonitoringGranted -> PermissionGuideStep.APP_CONTROL
        else -> requestedStep
    }

/**
 * Computes the screen position for the always-on-top live companion guide window.
 *
 * When System Settings' live window frame is available, the HUD anchors horizontally centered
 * directly underneath System Settings (clamped inside the display's usable bounds so it never
 * clips behind the Dock or off-screen). Otherwise, it docks centered near the bottom edge.
 */
internal fun computePermissionGuideHudPosition(
    hudSize: DpSize = PERMISSION_GUIDE_HUD_SIZE,
    usableBounds: Rectangle,
    systemSettingsBounds: MacScreenRect?,
    gap: Dp = PERMISSION_GUIDE_HUD_GAP,
    edgeMargin: Dp = PERMISSION_GUIDE_HUD_EDGE_MARGIN,
    fallbackBottomMargin: Dp = PERMISSION_GUIDE_HUD_FALLBACK_BOTTOM_MARGIN,
): WindowPosition {
    val usableX = usableBounds.x.dp
    val usableY = usableBounds.y.dp
    val usableW = usableBounds.width.dp
    val usableH = usableBounds.height.dp

    val minX =
        if (usableW >= hudSize.width + edgeMargin * 2) {
            usableX + edgeMargin
        } else {
            usableX
        }
    val maxX =
        if (usableW >= hudSize.width + edgeMargin * 2) {
            usableX + usableW - hudSize.width - edgeMargin
        } else {
            (usableX + usableW - hudSize.width).coerceAtLeast(minX)
        }
    val minY =
        if (usableH >= hudSize.height + edgeMargin * 2) {
            usableY + edgeMargin
        } else {
            usableY
        }
    val maxY =
        if (usableH >= hudSize.height + edgeMargin * 2) {
            usableY + usableH - hudSize.height - edgeMargin
        } else {
            (usableY + usableH - hudSize.height).coerceAtLeast(minY)
        }

    if (systemSettingsBounds != null) {
        val idealX = systemSettingsBounds.x.dp + (systemSettingsBounds.width.dp - hudSize.width) / 2
        val idealY = systemSettingsBounds.y.dp + systemSettingsBounds.height.dp + gap
        return WindowPosition(
            x = idealX.coerceIn(minX, maxX),
            y = idealY.coerceIn(minY, maxY),
        )
    }

    val fallbackX = (usableX + (usableW - hudSize.width) / 2).coerceIn(minX, maxX)
    val fallbackY = (usableY + usableH - hudSize.height - fallbackBottomMargin).coerceIn(minY, maxY)
    return WindowPosition(x = fallbackX, y = fallbackY)
}

private fun resolveUsableBoundsForAnchor(anchor: MacScreenRect?): Rectangle =
    runCatching {
        val ge = GraphicsEnvironment.getLocalGraphicsEnvironment()
        val devices = ge.screenDevices
        val centerX = anchor?.let { it.x + it.width / 2 }
        val centerY = anchor?.let { it.y + it.height / 2 }
        val targetDevice =
            if (centerX != null && centerY != null) {
                devices.firstOrNull { device ->
                    device.defaultConfiguration.bounds.contains(centerX, centerY)
                }
            } else {
                null
            } ?: ge.defaultScreenDevice
        val config = targetDevice.defaultConfiguration
        val insets =
            runCatching { Toolkit.getDefaultToolkit().getScreenInsets(config) }
                .getOrDefault(Insets(0, 0, 0, 0))
        usableScreenBounds(config.bounds, insets)
    }.getOrDefault(Rectangle(0, 0, 1440, 900))

/**
 * Always-on-top, non-focus-stealing live companion HUD anchored beneath macOS System Settings
 * while the user grants System & App Protection Override and Input Monitoring permissions.
 */
@Composable
fun PermissionGuideHudWindow(windowIcon: Painter?) {
    val appLaunchState = koinInject<DesktopAppLaunchState>()
    val appWindowManager = koinInject<DesktopAppWindowManager>()
    val appRestartService = koinInject<AppRestartService>()
    val configManager = koinInject<DesktopConfigManager>()
    val copywriter = koinInject<GlobalCopywriter>()
    val uiSupport = koinInject<UISupport>()
    val exitApplication = LocalExitApplication.current

    val hudInfo by appWindowManager.permissionGuideHudInfo.collectAsState()

    var snapshot by remember {
        mutableStateOf(
            MacosPermissionSnapshot(
                appControlGranted = appLaunchState.accessibilityPermissions,
                inputMonitoringGranted = appLaunchState.inputMonitoringPermissions,
                isSystemProtectionOverrideEra = MacosPermissionGuide.isSystemProtectionOverrideEra(),
            ),
        )
    }

    val initialPosition =
        remember {
            val anchor = MacAppUtils.getSystemSettingsWindowBounds()
            computePermissionGuideHudPosition(
                hudSize = PERMISSION_GUIDE_HUD_SIZE,
                usableBounds = resolveUsableBoundsForAnchor(anchor),
                systemSettingsBounds = anchor,
            )
        }
    val windowState =
        remember {
            WindowState(
                size = PERMISSION_GUIDE_HUD_SIZE,
                position = initialPosition,
            )
        }

    var userDragged by remember(hudInfo.requestId) { mutableStateOf(false) }
    var lastAutoPosition by remember(hudInfo.requestId) { mutableStateOf<WindowPosition?>(null) }

    // Poll live macOS TCC states continuously so Step 1 flips emerald green and advances to Step 2
    // the moment Touch ID / password confirmation completes inside System Settings.
    LaunchedEffect(hudInfo.show) {
        if (!hudInfo.show) return@LaunchedEffect
        while (true) {
            val current = withContext(ioDispatcher) { MacosPermissionGuide.readLiveSnapshot() }
            snapshot = current
            appLaunchState.accessibilityPermissions = current.appControlGranted
            appLaunchState.inputMonitoringPermissions = current.inputMonitoringGranted
            delay(700.milliseconds)
        }
    }

    // Track the live System Settings window frame and snap neatly beneath it unless the user
    // manually dragged the companion HUD to a custom spot.
    LaunchedEffect(hudInfo.show, hudInfo.requestId) {
        if (!hudInfo.show) return@LaunchedEffect
        var tick = 0
        while (true) {
            val currentPos = windowState.position
            val previousAuto = lastAutoPosition
            if (
                previousAuto != null &&
                currentPos is WindowPosition.Absolute &&
                previousAuto is WindowPosition.Absolute
            ) {
                val movedX = abs(currentPos.x.value - previousAuto.x.value)
                val movedY = abs(currentPos.y.value - previousAuto.y.value)
                if (movedX > 8f || movedY > 8f) {
                    userDragged = true
                }
            }

            if (!userDragged) {
                val settingsBounds = withContext(ioDispatcher) { MacAppUtils.getSystemSettingsWindowBounds() }
                val usable = resolveUsableBoundsForAnchor(settingsBounds)
                val targetPos =
                    computePermissionGuideHudPosition(
                        hudSize = PERMISSION_GUIDE_HUD_SIZE,
                        usableBounds = usable,
                        systemSettingsBounds = settingsBounds,
                    )
                lastAutoPosition = targetPos
                windowState.position = targetPos
            }
            tick++
            delay(if (tick <= 4) 250.milliseconds else 600.milliseconds)
        }
    }

    val effectiveStep =
        resolveEffectivePermissionGuideStep(
            requestedStep = hudInfo.focusedStep,
            snapshot = snapshot,
        )

    Window(
        onCloseRequest = appWindowManager::hidePermissionGuideHud,
        visible = hudInfo.show,
        state = windowState,
        title = appWindowManager.permissionGuideHudTitle,
        icon = windowIcon,
        alwaysOnTop = true,
        undecorated = true,
        transparent = true,
        resizable = false,
    ) {
        LaunchedEffect(window, hudInfo.requestId) {
            snapshotFlow { window.isDisplayable }.first { it }
            val windowHandle = window.windowHandle
            if (windowHandle == 0L) return@LaunchedEffect
            withContext(ioDispatcher) {
                MacAppUtils.configureFloatingGuideWindow(Pointer(windowHandle))
            }
        }

        DisposableEffect(window) {
            // Never steal keyboard/mouse focus away from System Settings when appearing or updating.
            window.isAutoRequestFocus = false
            onDispose {}
        }

        BubbleWindowContext {
            val isDark = LocalThemeState.current.isCurrentThemeDark
            PermissionGuideHudContent(
                snapshot = snapshot,
                focusedStep = effectiveStep,
                openedInputMonitoring = hudInfo.openedInputMonitoring,
                isDark = isDark,
                getText = { key -> copywriter.getText(key) },
                onSelectStep1 = {
                    uiSupport.jumpPrivacyAccessibility()
                },
                onSelectStep2 = {
                    uiSupport.jumpPrivacyInputMonitoring()
                },
                onReopenActivePane = {
                    if (effectiveStep == PermissionGuideStep.INPUT_MONITORING) {
                        uiSupport.jumpPrivacyInputMonitoring()
                    } else {
                        uiSupport.jumpPrivacyAccessibility()
                    }
                },
                onRevealAppInFinder = {
                    uiSupport.revealAppInFinder()
                },
                onRestart = {
                    appWindowManager.hidePermissionGuideHud()
                    configManager.updateConfig("showGrantAccessibility", false)
                    appRestartService.restart {
                        exitApplication(ExitMode.RESTART)
                    }
                },
                onDismiss = appWindowManager::hidePermissionGuideHud,
                headerWrapper = { header ->
                    WindowDraggableArea {
                        header()
                    }
                },
            )
        }
    }
}

@Composable
internal fun PermissionGuideHudContent(
    snapshot: MacosPermissionSnapshot,
    focusedStep: PermissionGuideStep,
    openedInputMonitoring: Boolean,
    isDark: Boolean,
    getText: (String) -> String,
    onSelectStep1: () -> Unit,
    onSelectStep2: () -> Unit,
    onReopenActivePane: () -> Unit,
    onRevealAppInFinder: () -> Unit,
    onRestart: () -> Unit,
    onDismiss: () -> Unit,
    headerWrapper: @Composable (@Composable () -> Unit) -> Unit = { content -> content() },
) {
    val is273 = snapshot.isSystemProtectionOverrideEra
    val shape = RoundedCornerShape(16.dp)
    val surfaceColor =
        if (isDark) {
            Color(0xFF171B24).copy(alpha = 0.96f)
        } else {
            Color(0xFFFCFDFF).copy(alpha = 0.97f)
        }
    val borderColor =
        if (snapshot.allGranted) {
            HudGrantedAccent.copy(alpha = if (isDark) 0.55f else 0.45f)
        } else if (isDark) {
            Color.White.copy(alpha = 0.14f)
        } else {
            Color(0xFF0F172A).copy(alpha = 0.11f)
        }
    val insetColor =
        if (isDark) {
            Color.White.copy(alpha = 0.045f)
        } else {
            Color(0xFF0F172A).copy(alpha = 0.035f)
        }
    val insetBorderColor =
        if (isDark) {
            Color.White.copy(alpha = 0.09f)
        } else {
            Color(0xFF0F172A).copy(alpha = 0.08f)
        }

    val step1ChipLabel =
        if (is273) {
            getText("macos_permission_hud_pill_step1_273")
        } else {
            getText("macos_permission_hud_pill_step1_legacy")
        }
    val step2ChipLabel = getText("macos_permission_hud_pill_step2")

    val microSteps: List<String> =
        when {
            snapshot.allGranted -> emptyList()
            focusedStep == PermissionGuideStep.APP_CONTROL && is273 ->
                listOf(
                    getText("macos_permission_hud_step1_273_a"),
                    getText("macos_permission_hud_step1_273_b"),
                    getText("macos_permission_hud_step1_273_c"),
                )
            focusedStep == PermissionGuideStep.APP_CONTROL ->
                listOf(
                    getText("macos_permission_hud_step1_legacy_a"),
                    getText("macos_permission_hud_step1_legacy_b"),
                    getText("macos_permission_hud_step1_legacy_c"),
                )
            else ->
                listOf(
                    getText("macos_permission_hud_step2_a"),
                    getText("macos_permission_hud_step2_b"),
                    getText("macos_permission_hud_step2_c"),
                )
        }

    val statusText =
        when {
            snapshot.allGranted -> getText("macos_permission_hud_status_ready")
            snapshot.appControlGranted && !snapshot.inputMonitoringGranted && !openedInputMonitoring ->
                getText("macos_permission_hud_status_step1_done")
            else -> getText("macos_permission_hud_status_listening")
        }

    Box(
        modifier =
            Modifier
                .fillMaxSize()
                .testTag("macos_permission_hud_root")
                .onPreviewKeyEvent { keyEvent ->
                    if (keyEvent.key == Key.Escape && keyEvent.type == KeyEventType.KeyDown) {
                        onDismiss()
                        true
                    } else {
                        false
                    }
                }.clip(shape)
                .background(surfaceColor)
                .border(1.dp, borderColor, shape),
    ) {
        // Subtle 1px top specular highlight rim matching macOS Liquid Glass surfaces.
        Box(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .align(Alignment.TopCenter)
                    .background(
                        if (isDark) Color.White.copy(alpha = 0.14f) else Color.White.copy(alpha = 0.92f),
                    ),
        )

        Column(
            modifier = Modifier.fillMaxSize().padding(horizontal = 14.dp, vertical = 11.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            // Row 1: Draggable header with title, macOS 27.3+ pill, clickable 2-step progress pills, and close button.
            headerWrapper {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = MaterialSymbols.Rounded.Drag_indicator,
                            contentDescription = null,
                            modifier = Modifier.size(15.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f),
                        )
                        Box(
                            modifier =
                                Modifier
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(
                                        if (snapshot.allGranted) {
                                            HudGrantedAccent
                                        } else {
                                            MaterialTheme.colorScheme.primary
                                        },
                                    ),
                        )
                        Text(
                            text = getText("macos_permission_hud_title"),
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        if (is273) {
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.72f),
                            ) {
                                Text(
                                    text = "macOS 27.3+",
                                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                    maxLines = 1,
                                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                                )
                            }
                        }
                    }

                    HudStepProgressPill(
                        stepNumber = 1,
                        label = step1ChipLabel,
                        granted = snapshot.appControlGranted,
                        active = !snapshot.allGranted && focusedStep == PermissionGuideStep.APP_CONTROL,
                        testTag = "macos_permission_hud_pill_1",
                        onClick = onSelectStep1,
                    )
                    Icon(
                        imageVector = MaterialSymbols.Rounded.Chevron_right,
                        contentDescription = null,
                        modifier = Modifier.size(14.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                    )
                    HudStepProgressPill(
                        stepNumber = 2,
                        label = step2ChipLabel,
                        granted = snapshot.inputMonitoringGranted,
                        active = !snapshot.allGranted && focusedStep == PermissionGuideStep.INPUT_MONITORING,
                        testTag = "macos_permission_hud_pill_2",
                        onClick = onSelectStep2,
                    )

                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier.size(26.dp).testTag("macos_permission_hud_close_btn"),
                    ) {
                        Icon(
                            imageVector = MaterialSymbols.Rounded.Close,
                            contentDescription = getText("cancel"),
                            modifier = Modifier.size(15.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            // Row 2: Live step-by-step action trail mirroring the active System Settings pane above.
            if (snapshot.allGranted) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = HudGrantedAccent.copy(alpha = if (isDark) 0.14f else 0.10f),
                    border = BorderStroke(1.dp, HudGrantedAccent.copy(alpha = 0.38f)),
                    modifier = Modifier.fillMaxWidth().testTag("macos_permission_hud_ready_banner"),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Box(
                            modifier =
                                Modifier
                                    .size(28.dp)
                                    .clip(CircleShape)
                                    .background(HudGrantedAccent.copy(alpha = 0.22f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = MaterialSymbols.Rounded.Check,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                                tint = HudGrantedAccent,
                            )
                        }
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = getText("macos_permission_hud_ready_title"),
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = getText("macos_permission_hud_ready_desc"),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth().testTag("macos_permission_hud_microsteps"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        microSteps.forEachIndexed { index, label ->
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = insetColor,
                                border = BorderStroke(1.dp, insetBorderColor),
                                modifier = Modifier.weight(1f).height(62.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxSize().padding(horizontal = 9.dp, vertical = 7.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                                ) {
                                    Box(
                                        modifier =
                                            Modifier
                                                .size(20.dp)
                                                .clip(CircleShape)
                                                .background(
                                                    MaterialTheme.colorScheme.primary.copy(
                                                        alpha = if (isDark) 0.22f else 0.14f,
                                                    ),
                                                ),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text(
                                            text = "${index + 1}",
                                            style =
                                                MaterialTheme.typography.labelSmall.copy(
                                                    fontWeight = FontWeight.Bold,
                                                    fontSize = 11.sp,
                                                ),
                                            color = MaterialTheme.colorScheme.primary,
                                        )
                                    }
                                    Text(
                                        text = label,
                                        style =
                                            MaterialTheme.typography.bodySmall.copy(
                                                fontSize = 11.5.sp,
                                                lineHeight = 15.sp,
                                                fontWeight = FontWeight.Medium,
                                            ),
                                        color = MaterialTheme.colorScheme.onSurface,
                                        maxLines = 3,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            }
                            if (index < microSteps.lastIndex) {
                                Icon(
                                    imageVector = MaterialSymbols.Rounded.Chevron_right,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f),
                                )
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Icon(
                            imageVector = MaterialSymbols.Rounded.Info,
                            contentDescription = null,
                            modifier = Modifier.size(13.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
                        )
                        Text(
                            text = getText("macos_permission_upgrade_tip"),
                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp, lineHeight = 14.sp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }

            // Row 3: Live status readout + inline recovery / next-step / restart actions.
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.labelSmall,
                    color =
                        if (
                            snapshot.allGranted ||
                            (snapshot.appControlGranted && !snapshot.inputMonitoringGranted && !openedInputMonitoring)
                        ) {
                            HudGrantedAccent
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).testTag("macos_permission_hud_status_text"),
                )

                if (!snapshot.allGranted) {
                    TextButton(
                        onClick = onRevealAppInFinder,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                        modifier = Modifier.heightIn(min = 30.dp).testTag("macos_permission_hud_reveal_btn"),
                    ) {
                        Text(
                            text = getText("macos_permission_reveal_app_btn"),
                            style = MaterialTheme.typography.labelSmall,
                        )
                    }
                    OutlinedButton(
                        onClick = onReopenActivePane,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier.heightIn(min = 30.dp).testTag("macos_permission_hud_reopen_btn"),
                    ) {
                        Text(
                            text = getText("macos_permission_hud_reopen_btn"),
                            style = MaterialTheme.typography.labelSmall,
                        )
                    }
                } else {
                    TextButton(
                        onClick = onDismiss,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier.heightIn(min = 30.dp),
                    ) {
                        Text(
                            text = getText("cancel"),
                            style = MaterialTheme.typography.labelSmall,
                        )
                    }
                }

                when {
                    snapshot.allGranted -> {
                        Button(
                            onClick = onRestart,
                            colors =
                                ButtonDefaults.buttonColors(
                                    containerColor = HudGrantedAccent,
                                    contentColor = Color.White,
                                ),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                            modifier = Modifier.heightIn(min = 30.dp).testTag("macos_permission_hud_primary_btn"),
                        ) {
                            Text(
                                text = getText("restart"),
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            )
                        }
                    }
                    focusedStep == PermissionGuideStep.INPUT_MONITORING && !openedInputMonitoring -> {
                        Button(
                            onClick = onSelectStep2,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                            modifier = Modifier.heightIn(min = 30.dp).testTag("macos_permission_hud_primary_btn"),
                        ) {
                            Text(
                                text = getText("macos_permission_hud_next_input_monitoring_btn"),
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            )
                        }
                    }
                    focusedStep == PermissionGuideStep.INPUT_MONITORING && openedInputMonitoring -> {
                        Button(
                            onClick = onRestart,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                            modifier = Modifier.heightIn(min = 30.dp).testTag("macos_permission_hud_primary_btn"),
                        ) {
                            Text(
                                text = getText("macos_permission_hud_restart_apply_btn"),
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            )
                        }
                    }
                    focusedStep == PermissionGuideStep.APP_CONTROL && snapshot.inputMonitoringGranted -> {
                        Button(
                            onClick = onSelectStep1,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                            modifier = Modifier.heightIn(min = 30.dp).testTag("macos_permission_hud_primary_btn"),
                        ) {
                            Text(
                                text =
                                    if (is273) {
                                        getText("macos_permission_open_override_btn")
                                    } else {
                                        getText("macos_permission_open_accessibility_btn")
                                    },
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            )
                        }
                    }
                    else -> {
                        Button(
                            onClick = onSelectStep2,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                            modifier = Modifier.heightIn(min = 30.dp).testTag("macos_permission_hud_primary_btn"),
                        ) {
                            Text(
                                text = getText("macos_permission_hud_next_input_monitoring_btn"),
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HudStepProgressPill(
    stepNumber: Int,
    label: String,
    granted: Boolean,
    active: Boolean,
    testTag: String,
    onClick: () -> Unit,
) {
    val bgColor =
        when {
            granted -> HudGrantedAccent.copy(alpha = 0.16f)
            active -> MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
            else -> MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.5f)
        }
    val borderColor =
        when {
            granted -> HudGrantedAccent.copy(alpha = 0.45f)
            active -> MaterialTheme.colorScheme.primary.copy(alpha = 0.55f)
            else -> MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
        }
    val textColor =
        when {
            granted -> HudGrantedAccent
            active -> MaterialTheme.colorScheme.primary
            else -> MaterialTheme.colorScheme.onSurfaceVariant
        }

    Surface(
        shape = RoundedCornerShape(999.dp),
        color = bgColor,
        border = BorderStroke(1.dp, borderColor),
        modifier =
            Modifier
                .clip(RoundedCornerShape(999.dp))
                .clickable(onClick = onClick)
                .testTag(testTag),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (granted) {
                Icon(
                    imageVector = MaterialSymbols.Rounded.Check,
                    contentDescription = null,
                    modifier = Modifier.size(12.dp),
                    tint = HudGrantedAccent,
                )
            } else {
                Text(
                    text = "$stepNumber.",
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold, fontSize = 11.sp),
                    color = textColor,
                )
            }
            Text(
                text = label,
                style =
                    MaterialTheme.typography.labelSmall.copy(
                        fontWeight = if (active || granted) FontWeight.SemiBold else FontWeight.Medium,
                        fontSize = 11.sp,
                    ),
                color = textColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
