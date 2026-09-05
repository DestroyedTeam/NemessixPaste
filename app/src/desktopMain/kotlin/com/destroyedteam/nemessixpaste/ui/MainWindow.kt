package com.destroyedteam.nemessixpaste.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.window.WindowDraggableArea
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.Text
import androidx.compose.material3.TooltipAnchorPosition
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults.rememberTooltipPositionProvider
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPosition
import androidx.navigation.compose.currentBackStackEntryAsState
import com.composables.icons.materialsymbols.MaterialSymbols
import com.composables.icons.materialsymbols.rounded.Close
import com.composables.icons.materialsymbols.rounded.Push_pin
import com.composables.icons.materialsymbols.roundedfilled.Push_pin
import com.destroyedteam.nemessixpaste.app.DesktopAppLaunchState
import com.destroyedteam.nemessixpaste.app.DesktopAppSize
import com.destroyedteam.nemessixpaste.app.DesktopAppWindowManager
import com.destroyedteam.nemessixpaste.cli.CliSymlinkService
import com.destroyedteam.nemessixpaste.cli.CliSymlinkState
import com.destroyedteam.nemessixpaste.config.DesktopConfigManager
import com.destroyedteam.nemessixpaste.i18n.GlobalCopywriter
import com.destroyedteam.nemessixpaste.platform.Platform
import com.destroyedteam.nemessixpaste.platform.windows.api.Dwmapi
import com.destroyedteam.nemessixpaste.ui.DesktopContext.MainWindowContext
import com.destroyedteam.nemessixpaste.ui.base.GeneralIconButton
import com.destroyedteam.nemessixpaste.ui.settings.GrantAccessibilityDialog
import com.destroyedteam.nemessixpaste.ui.settings.InstallCliDialog
import com.destroyedteam.nemessixpaste.ui.theme.AppUIColors
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.large2X
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.medium
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.tiny2XRoundedCornerShape
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.xxLarge
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.platform.win32.WinDef
import org.koin.compose.koinInject
import java.awt.Dimension
import kotlin.math.roundToInt

// Horizontal space reserved on macOS for the system traffic light buttons.
private val MAC_TRAFFIC_LIGHT_INSET = 78.dp

// Width of the custom close button hot zone on Windows/Linux.
private val CLOSE_BUTTON_WIDTH = 48.dp

@Composable
fun MainWindow(windowIcon: Painter?) {
    val appLaunchState = koinInject<DesktopAppLaunchState>()
    val appSize = koinInject<DesktopAppSize>()
    val appWindowManager = koinInject<DesktopAppWindowManager>()
    val configManager = koinInject<DesktopConfigManager>()
    val copywriter = koinInject<GlobalCopywriter>()
    val platform = koinInject<Platform>()

    val navController = LocalNavHostController.current
    val backStackEntry by navController.currentBackStackEntryAsState()
    val rootRouteName = backStackEntry?.destination?.let(::getRootRouteName)
    val isSettingsWorkspace = isSettingsWorkspaceRoute(rootRouteName)

    val alwaysOnTop by appWindowManager.alwaysOnTopMainWindow.collectAsState()
    val mainWindowInfo by appWindowManager.mainWindowInfo.collectAsState()

    val pushpinPadding by remember {
        mutableStateOf(appSize.getPinPushEndPadding())
    }

    val appSizeValue = LocalDesktopAppSizeValueState.current

    val config by configManager.config.collectAsState()

    val isMacos = remember { platform.isMacos() }
    val isWindows = remember { platform.isWindows() }
    var accessibilityPromptDismissed by remember { mutableStateOf(false) }

    LaunchedEffect(isSettingsWorkspace, mainWindowInfo.show, mainWindowInfo.presentationId) {
        if (mainWindowInfo.show) {
            mainWindowInfo.state.size =
                if (isSettingsWorkspace) {
                    appSize.getClampedSettingsWindowSize()
                } else {
                    appSize.getClampedMainWindowSize()
                }
            mainWindowInfo.state.position = WindowPosition(Alignment.Center)
        }
    }

    Window(
        onCloseRequest = {
            appWindowManager.hideMainWindow()
        },
        visible = mainWindowInfo.show,
        state = mainWindowInfo.state,
        title = appWindowManager.mainWindowTitle,
        icon = windowIcon,
        alwaysOnTop = alwaysOnTop,
        resizable = isSettingsWorkspace,
        // Keep native decoration on macOS so the system can draw the traffic lights;
        // Windows/Linux paint the whole title bar themselves.
        undecorated = !isMacos,
    ) {
        DisposableEffect(Unit) {
            // Set window reference for manager
            appWindowManager.mainComposeWindow = window

            when {
                isMacos -> {
                    // JBR / Apple JDK client properties:
                    // - fullWindowContent: extend Compose content into the title bar
                    // - transparentTitleBar: make the system title bar background transparent
                    // - windowTitleVisible: hide the system-drawn title text
                    window.rootPane.apply {
                        putClientProperty("apple.awt.fullWindowContent", true)
                        putClientProperty("apple.awt.transparentTitleBar", true)
                        putClientProperty("apple.awt.windowTitleVisible", false)
                    }
                }
                isWindows -> {
                    // Apply rounded corners on Windows (Win11 Build 22000+, silently ignored on older versions)
                    applyWindowsRoundedCorners(window)
                }
            }

            onDispose {
                appWindowManager.mainComposeWindow = null
            }
        }

        val settingsWindowSize =
            remember(isSettingsWorkspace, mainWindowInfo.show) {
                appSize.getClampedSettingsWindowSize()
            }
        DisposableEffect(window, isSettingsWorkspace, settingsWindowSize) {
            window.minimumSize =
                if (isSettingsWorkspace) {
                    Dimension(
                        minOf(
                            DesktopAppSize.SETTINGS_MIN_WINDOW_SIZE.width,
                            settingsWindowSize.width,
                        ).value.roundToInt(),
                        minOf(
                            DesktopAppSize.SETTINGS_MIN_WINDOW_SIZE.height,
                            settingsWindowSize.height,
                        ).value.roundToInt(),
                    )
                } else {
                    Dimension(0, 0)
                }
            onDispose {}
        }

        Column(modifier = Modifier.fillMaxWidth()) {
            val titleBarHeight =
                if (isSettingsWorkspace) {
                    DesktopAppSize.SETTINGS_TITLE_BAR_HEIGHT
                } else {
                    appSizeValue.windowDecorationHeight
                }
            val titleBarOuterModifier =
                Modifier
                    .fillMaxWidth()
                    .height(titleBarHeight)
                    .background(AppUIColors.appBackground)

            // Single Row layout for all platforms.
            //   - macOS: pin only; padding(start) reserves space for the traffic lights.
            //   - Windows/Linux: pin followed by a full-height close button on the right.
            val titleBarContent: @Composable () -> Unit = {
                Box(modifier = Modifier.fillMaxSize()) {
                    if (isSettingsWorkspace) {
                        if (isMacos) {
                            Text(
                                text =
                                    "${appWindowManager.mainWindowTitle} " +
                                        copywriter.getText(Settings.NAME),
                                modifier = Modifier.align(Alignment.Center),
                                color = MaterialTheme.colorScheme.onSurface,
                                style = MaterialTheme.typography.labelLarge,
                            )
                        } else {
                            Row(
                                modifier =
                                    Modifier
                                        .align(Alignment.CenterStart)
                                        .padding(start = medium),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(medium),
                            ) {
                                windowIcon?.let { icon ->
                                    Icon(
                                        painter = icon,
                                        contentDescription = null,
                                        modifier = Modifier.size(xxLarge),
                                        tint = Color.Unspecified,
                                    )
                                }
                                Text(
                                    text =
                                        "${appWindowManager.mainWindowTitle} " +
                                            copywriter.getText(Settings.NAME),
                                    color = MaterialTheme.colorScheme.onSurface,
                                    style = MaterialTheme.typography.labelLarge,
                                )
                            }
                        }

                        HorizontalDivider(
                            modifier = Modifier.align(Alignment.BottomCenter),
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f),
                        )
                    }

                    Row(
                        modifier =
                            Modifier
                                .fillMaxSize()
                                .padding(start = if (isMacos) MAC_TRAFFIC_LIGHT_INSET else 0.dp),
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.End,
                    ) {
                        if (!isSettingsWorkspace) {
                            GeneralIconButton(
                                modifier =
                                    Modifier.padding(
                                        top = medium,
                                        end = pushpinPadding,
                                    ),
                                imageVector =
                                    if (alwaysOnTop) {
                                        MaterialSymbols.RoundedFilled.Push_pin
                                    } else {
                                        MaterialSymbols.Rounded.Push_pin
                                    },
                                desc = "always_on_top",
                                colors =
                                    IconButtonDefaults.iconButtonColors(
                                        containerColor = Color.Transparent,
                                        contentColor = MaterialTheme.colorScheme.onSurface,
                                    ),
                                buttonSize = xxLarge,
                                iconSize = large2X,
                                shape = tiny2XRoundedCornerShape,
                                onClick = {
                                    appWindowManager.switchAlwaysOnTopMainWindow()
                                },
                            )
                        }

                        if (!isMacos) {
                            // Close is handled by the system traffic lights on macOS;
                            // Windows/Linux paint their own close button at the top-right.
                            TitleBarCloseButton(
                                modifier =
                                    Modifier
                                        .width(CLOSE_BUTTON_WIDTH)
                                        .fillMaxHeight(),
                                onClick = { appWindowManager.hideMainWindow() },
                            )
                        }
                    }
                }
            }

            if (isMacos) {
                // macOS already provides title bar dragging via the system frame.
                Box(modifier = titleBarOuterModifier) { titleBarContent() }
            } else {
                // Windows/Linux: undecorated window, drag handled by Compose.
                WindowDraggableArea {
                    Box(modifier = titleBarOuterModifier) { titleBarContent() }
                }
            }

            if (isMacos) {
                DesktopMenuBar()
            }

            MainWindowContext(mainWindowInfo) {
                NemessixPasteMainWindowContent(isSettingsWorkspace)
                val accessibilityDialogShowing =
                    isMacos &&
                        !isSettingsWorkspace &&
                        config.showGrantAccessibility &&
                        !appLaunchState.accessibilityPermissions &&
                        !accessibilityPromptDismissed
                if (accessibilityDialogShowing) {
                    GrantAccessibilityDialog {
                        accessibilityPromptDismissed = true
                        configManager.updateConfig("showGrantAccessibility", false)
                    }
                } else if (isMacos && config.showInstallCliPrompt) {
                    // One-time offer to install the `nemessixpaste` terminal
                    // command (D6 PATH integration; symlink state probed once
                    // at app startup). Deferred while the accessibility
                    // dialog is up so prompts never stack.
                    val cliSymlinkService = koinInject<CliSymlinkService>()
                    val cliSymlinkState by cliSymlinkService.state.collectAsState()
                    if (cliSymlinkState == CliSymlinkState.NOT_INSTALLED) {
                        InstallCliDialog {
                            configManager.updateConfig("showInstallCliPrompt", false)
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TitleBarCloseButton(
    modifier: Modifier,
    onClick: () -> Unit,
) {
    val copywriter = koinInject<GlobalCopywriter>()

    val interactionSource = remember { MutableInteractionSource() }
    val isHovered by interactionSource.collectIsHoveredAsState()

    val containerColor by animateColorAsState(
        targetValue =
            if (isHovered) {
                MaterialTheme.colorScheme.error
            } else {
                Color.Transparent
            },
        label = "closeButtonBackground",
    )
    val iconColor by animateColorAsState(
        targetValue =
            if (isHovered) {
                MaterialTheme.colorScheme.onError
            } else {
                MaterialTheme.colorScheme.onSurface
            },
        label = "closeButtonTint",
    )

    val tooltipState = rememberTooltipState()
    val positionProvider = rememberTooltipPositionProvider(TooltipAnchorPosition.Below)

    // Layout modifiers (align/width/fillMaxHeight) must be on TooltipBox itself
    // — TooltipBox is the actual child of the parent BoxScope, so ParentData
    // like Alignment.TopEnd has to attach there to take effect. The inner Box
    // then fills the slot TooltipBox lays out and owns hover/click visuals.
    TooltipBox(
        positionProvider = positionProvider,
        tooltip = {
            PlainTooltip {
                Text(copywriter.getText("hide_window"))
            }
        },
        state = tooltipState,
        modifier = modifier,
    ) {
        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .background(containerColor)
                    .clickable(
                        interactionSource = interactionSource,
                        indication = null,
                        onClick = onClick,
                    ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = MaterialSymbols.Rounded.Close,
                contentDescription = copywriter.getText("hide_window"),
                modifier = Modifier.size(large2X),
                tint = iconColor,
            )
        }
    }
}

private fun applyWindowsRoundedCorners(window: java.awt.Window) {
    val hwnd = WinDef.HWND(Native.getWindowPointer(window))
    val cornerPreference = Memory(4).apply { setInt(0, Dwmapi.DWMWCP_ROUND) }
    Dwmapi.INSTANCE.DwmSetWindowAttribute(
        hwnd,
        Dwmapi.DWMWA_WINDOW_CORNER_PREFERENCE,
        cornerPreference,
        4,
    )
}
