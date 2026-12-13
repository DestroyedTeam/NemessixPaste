package com.destroyedteam.nemessixpaste.app

import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.WindowState
import com.destroyedteam.nemessixpaste.config.DesktopConfigManager
import com.destroyedteam.nemessixpaste.listener.ActiveGraphicsDevice
import com.destroyedteam.nemessixpaste.platform.Platform
import com.destroyedteam.nemessixpaste.platform.linux.portal.WaylandSession
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.huge
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.medium
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.small3X
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.xxLarge
import com.destroyedteam.nemessixpaste.utils.GlobalCoroutineScope.ioCoroutineDispatcher
import com.github.kwhat.jnativehook.mouse.NativeMouseEvent
import com.github.kwhat.jnativehook.mouse.NativeMouseListener
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.awt.GraphicsDevice
import java.awt.GraphicsEnvironment
import java.awt.Insets
import java.awt.MouseInfo
import java.awt.Point
import java.awt.Rectangle
import java.awt.Toolkit
import kotlin.math.abs
import kotlin.math.roundToInt
import com.destroyedteam.nemessixpaste.utils.contains as containsNativePoint

internal const val LINUX_WAYLAND_FALLBACK_TOP_INSET_DP: Int = 32
private const val LINUX_WAYLAND_FALLBACK_MIN_SCREEN_HEIGHT_DP: Int = 480

internal fun usableScreenBounds(
    screenBounds: Rectangle,
    insets: Insets,
): Rectangle =
    Rectangle(
        screenBounds.x + insets.left,
        screenBounds.y + insets.top,
        (screenBounds.width - insets.left - insets.right).coerceAtLeast(1),
        (screenBounds.height - insets.top - insets.bottom).coerceAtLeast(1),
    )

internal fun normalizeScreenBoundsForScale(
    screenBounds: Rectangle,
    displayModeWidth: Int,
    displayModeHeight: Int,
    scaleX: Double,
    scaleY: Double,
): Rectangle {
    val safeScaleX = if (scaleX.isFinite() && scaleX > 0.0) scaleX else 1.0
    val safeScaleY = if (scaleY.isFinite() && scaleY > 0.0) scaleY else 1.0

    // Standard AWT already divides configuration.bounds by defaultTransform scale
    // (bounds.width * scaleX ~= displayModeWidth). Only divide when a Linux/XWayland
    // runtime reports raw physical bounds alongside a >1.0 transform scale.
    val xAlreadyScaled =
        displayModeWidth > 0 &&
            safeScaleX > 1.05 &&
            abs(screenBounds.width * safeScaleX - displayModeWidth) <= abs(screenBounds.width - displayModeWidth)
    val yAlreadyScaled =
        displayModeHeight > 0 &&
            safeScaleY > 1.05 &&
            abs(screenBounds.height * safeScaleY - displayModeHeight) <= abs(screenBounds.height - displayModeHeight)

    val needsDivideX =
        safeScaleX > 1.05 &&
            !xAlreadyScaled &&
            displayModeWidth > 0 &&
            screenBounds.width >= displayModeWidth
    val needsDivideY =
        safeScaleY > 1.05 &&
            !yAlreadyScaled &&
            displayModeHeight > 0 &&
            screenBounds.height >= displayModeHeight

    val logicalX = if (needsDivideX) (screenBounds.x / safeScaleX).roundToInt() else screenBounds.x
    val logicalY = if (needsDivideY) (screenBounds.y / safeScaleY).roundToInt() else screenBounds.y
    val logicalW = if (needsDivideX) (screenBounds.width / safeScaleX).roundToInt() else screenBounds.width
    val logicalH = if (needsDivideY) (screenBounds.height / safeScaleY).roundToInt() else screenBounds.height
    return Rectangle(logicalX, logicalY, logicalW.coerceAtLeast(1), logicalH.coerceAtLeast(1))
}

internal fun effectiveScreenInsets(
    rawInsets: Insets,
    rawScreenBounds: Rectangle,
    logicalScreenBounds: Rectangle,
    scaleX: Double = 1.0,
    scaleY: Double = 1.0,
    isLinux: Boolean = false,
    isWayland: Boolean = false,
): Insets {
    val safeScaleX = if (scaleX.isFinite() && scaleX > 0.0) scaleX else 1.0
    val safeScaleY = if (scaleY.isFinite() && scaleY > 0.0) scaleY else 1.0
    val dividedX = safeScaleX > 1.05 && rawScreenBounds.width > logicalScreenBounds.width
    val dividedY = safeScaleY > 1.05 && rawScreenBounds.height > logicalScreenBounds.height

    var top = (if (dividedY) (rawInsets.top / safeScaleY).roundToInt() else rawInsets.top).coerceAtLeast(0)
    var bottom = (if (dividedY) (rawInsets.bottom / safeScaleY).roundToInt() else rawInsets.bottom).coerceAtLeast(0)
    var left = (if (dividedX) (rawInsets.left / safeScaleX).roundToInt() else rawInsets.left).coerceAtLeast(0)
    var right = (if (dividedX) (rawInsets.right / safeScaleX).roundToInt() else rawInsets.right).coerceAtLeast(0)

    // Guard against corrupted or oversized platform inset reports collapsing the workarea.
    val minRemaining = DesktopAppSize.MIN_PLAUSIBLE_USABLE_SIZE_DP
    if (logicalScreenBounds.height > minRemaining && top + bottom > logicalScreenBounds.height - minRemaining) {
        val maxVerticalInsets = (logicalScreenBounds.height - minRemaining).coerceAtLeast(0)
        top = minOf(top, maxVerticalInsets)
        bottom = minOf(bottom, (maxVerticalInsets - top).coerceAtLeast(0))
    }
    if (logicalScreenBounds.width > minRemaining && left + right > logicalScreenBounds.width - minRemaining) {
        val maxHorizontalInsets = (logicalScreenBounds.width - minRemaining).coerceAtLeast(0)
        left = minOf(left, maxHorizontalInsets)
        right = minOf(right, (maxHorizontalInsets - left).coerceAtLeast(0))
    }

    // Under XWayland / Wayland compositors where _NET_WORKAREA is absent or all zeros,
    // reserve a conservative top panel margin so SearchWindow and BubbleWindow stay below
    // the GNOME top bar instead of being clipped or pushed down unexpectedly.
    if (
        isLinux &&
        isWayland &&
        top == 0 &&
        bottom == 0 &&
        left == 0 &&
        right == 0 &&
        logicalScreenBounds.height >= LINUX_WAYLAND_FALLBACK_MIN_SCREEN_HEIGHT_DP
    ) {
        top = LINUX_WAYLAND_FALLBACK_TOP_INSET_DP
    }

    return Insets(top, left, bottom, right)
}

internal fun resolveSearchUsableBounds(
    screenBounds: Rectangle,
    rawInsets: Insets,
    displayModeWidth: Int = screenBounds.width,
    displayModeHeight: Int = screenBounds.height,
    scaleX: Double = 1.0,
    scaleY: Double = 1.0,
    isLinux: Boolean = false,
    isWayland: Boolean = false,
): Rectangle {
    val logicalBounds =
        normalizeScreenBoundsForScale(
            screenBounds = screenBounds,
            displayModeWidth = displayModeWidth,
            displayModeHeight = displayModeHeight,
            scaleX = scaleX,
            scaleY = scaleY,
        )
    val insets =
        effectiveScreenInsets(
            rawInsets = rawInsets,
            rawScreenBounds = screenBounds,
            logicalScreenBounds = logicalBounds,
            scaleX = scaleX,
            scaleY = scaleY,
            isLinux = isLinux,
            isWayland = isWayland,
        )
    return usableScreenBounds(logicalBounds, insets)
}

internal fun clampSearchWindowHeight(
    requestedHeight: Int,
    usableHeight: Int,
): Int {
    val boundedRequest =
        requestedHeight.coerceIn(
            DesktopAppSize.MIN_SEARCH_WINDOW_HEIGHT,
            DesktopAppSize.MAX_SEARCH_WINDOW_HEIGHT,
        )
    if (usableHeight < DesktopAppSize.MIN_PLAUSIBLE_USABLE_SIZE_DP) {
        return boundedRequest
    }
    val maxShelfHeight = (usableHeight - DesktopAppSize.SCREEN_CLAMP_MARGIN_DP).coerceAtLeast(1)
    return minOf(boundedRequest, maxShelfHeight).coerceAtLeast(1)
}

internal fun clampWindowBoundsToUsableArea(
    actual: Rectangle,
    target: Rectangle,
    usableBounds: Rectangle,
): Rectangle {
    if (usableBounds.width <= 0 || usableBounds.height <= 0) {
        return target
    }
    val clampedWidth = target.width.coerceIn(1, usableBounds.width)
    val clampedHeight = target.height.coerceIn(1, usableBounds.height)
    val minX = usableBounds.x
    val maxX = (usableBounds.x + usableBounds.width - clampedWidth).coerceAtLeast(minX)
    val minY = usableBounds.y
    val maxY = (usableBounds.y + usableBounds.height - clampedHeight).coerceAtLeast(minY)

    val actualInside =
        actual.width == clampedWidth &&
            actual.height == clampedHeight &&
            actual.x in minX..maxX &&
            actual.y in minY..maxY
    if (actualInside) {
        return actual
    }
    return Rectangle(
        target.x.coerceIn(minX, maxX),
        target.y.coerceIn(minY, maxY),
        clampedWidth,
        clampedHeight,
    )
}

internal fun searchShelfBounds(
    usableBounds: Rectangle,
    height: Int,
    init: Boolean,
): Rectangle {
    val effectiveHeight = if (init) height else clampSearchWindowHeight(height, usableBounds.height)
    val y =
        if (init) {
            usableBounds.y + usableBounds.height
        } else {
            (usableBounds.y + usableBounds.height - effectiveHeight).coerceAtLeast(usableBounds.y)
        }
    return Rectangle(
        usableBounds.x,
        y,
        usableBounds.width,
        effectiveHeight,
    )
}

class DesktopAppSize(
    private val platform: Platform,
    private val configManager: DesktopConfigManager,
) : AppSize,
    NativeMouseListener,
    ActiveGraphicsDevice {

    companion object {

        // Reasonable range around the 332dp default (roughly ±25%)
        const val MIN_SEARCH_WINDOW_HEIGHT: Int = 250
        const val MAX_SEARCH_WINDOW_HEIGHT: Int = 420

        // Gap kept between a clamped height and the usable screen edge, so the
        // window never renders edge-to-edge even when the platform reports no screen
        // insets (common under XWayland, where panel/taskbar insets are unavailable).
        internal val SCREEN_CLAMP_MARGIN_DP: Int = xxLarge.value.toInt()
        private val SCREEN_CLAMP_MARGIN = xxLarge

        // Usable heights below this are treated as implausible platform reports
        // (headless quirks, transient display configs) rather than real screens,
        // in which case clamping is skipped entirely.
        internal const val MIN_PLAUSIBLE_USABLE_SIZE_DP: Int = 200
        private val MIN_PLAUSIBLE_USABLE_SIZE = MIN_PLAUSIBLE_USABLE_SIZE_DP.dp

        /**
         * Direction B gives Settings its own resizable workspace instead of forcing
         * the searchable split view into the legacy 600 x 700 two-column shell.
         */
        val SETTINGS_WINDOW_SIZE = DpSize(width = 1100.dp, height = 760.dp)
        private val WINDOWS_SETTINGS_WINDOW_SIZE = DpSize(width = 1160.dp, height = 760.dp)
        private val LINUX_SETTINGS_WINDOW_SIZE = DpSize(width = 1080.dp, height = 760.dp)
        val SETTINGS_MIN_WINDOW_SIZE = DpSize(width = 620.dp, height = 560.dp)
        val SETTINGS_TITLE_BAR_HEIGHT: Dp = 52.dp

        /**
         * The design size assumes it always fits on screen, which breaks on small or
         * heavily scaled displays (e.g. XWayland misreporting a 2.5x scale, #4759):
         * a 700dp-tall window can exceed the physical screen and gets pinned to full
         * height. Clamping the height against the usable screen area keeps the
         * declared window size valid regardless of what scale factor the runtime
         * detected. The width is deliberately left at the design value: the
         * two-column 600dp layout does not reflow, and height overflow is the
         * failure mode observed in practice.
         */
        fun clampMainWindowSize(
            designSize: DpSize,
            usableScreenSize: DpSize,
        ): DpSize {
            if (usableScreenSize.height < MIN_PLAUSIBLE_USABLE_SIZE) {
                return designSize
            }
            return DpSize(
                width = designSize.width,
                height =
                    minOf(
                        designSize.height,
                        usableScreenSize.height - SCREEN_CLAMP_MARGIN,
                    ),
            )
        }

        /**
         * Settings can reflow, so unlike [clampMainWindowSize] both dimensions
         * are constrained to the current usable screen. The small-screen guard
         * avoids replacing a valid design size with transient/headless values.
         */
        fun clampWorkspaceWindowSize(
            designSize: DpSize,
            usableScreenSize: DpSize,
        ): DpSize {
            if (
                usableScreenSize.width < MIN_PLAUSIBLE_USABLE_SIZE ||
                usableScreenSize.height < MIN_PLAUSIBLE_USABLE_SIZE
            ) {
                return designSize
            }
            return DpSize(
                width = minOf(designSize.width, usableScreenSize.width - SCREEN_CLAMP_MARGIN),
                height = minOf(designSize.height, usableScreenSize.height - SCREEN_CLAMP_MARGIN),
            )
        }

        // Title bar height as a fixed proportion of the paste card, matching
        // the original 60dp title on a 252dp card at the 332dp default.
        private const val SIDE_TITLE_HEIGHT_RATIO: Float = 60f / 252f

        // Frozen Direction-B reference geometry at a 360dp shelf height.
        private const val SIDE_SEARCH_TOP_BAR_HEIGHT_RATIO: Float = 82f / 360f
        private const val SIDE_SEARCH_RAIL_GAP_RATIO: Float = 14f / 360f
        private const val SIDE_SEARCH_FOOTER_HEIGHT_RATIO: Float = 38f / 360f
        private const val SIDE_PASTE_ASPECT_RATIO: Float = 300.8f / 226f

        private fun createAppSizeValue(searchWindowHeight: Int): DesktopAppSizeValue {
            // --- Basic Constants ---
            val deviceHeight: Dp = huge
            val settingsItemHeight: Dp = 40.dp
            val notificationViewMinWidth: Dp = 280.dp
            val notificationViewMaxWidth: Dp = 400.dp
            val tokenViewWidth: Dp = 320.dp

            // --- Main Window Calculation ---
            val mainMenuSize = DpSize(width = 160.dp, height = 700.dp)
            val mainContentSize = DpSize(width = 440.dp, height = 700.dp)

            val mainWindowSize =
                DpSize(
                    width = mainMenuSize.width + mainContentSize.width,
                    height = 700.dp,
                )

            val dialogWidth = 360.dp

            val windowDecorationHeight: Dp = 64.dp

            // --- Paste ---
            val mainPasteSize = DpSize(width = 408.dp, height = 100.dp)

            // --- Side Search Calculation ---
            val sideSearchWindowHeight: Dp =
                searchWindowHeight
                    .coerceIn(MIN_SEARCH_WINDOW_HEIGHT, MAX_SEARCH_WINDOW_HEIGHT)
                    .dp
            val sideSearchTopBarHeight: Dp =
                sideSearchWindowHeight * SIDE_SEARCH_TOP_BAR_HEIGHT_RATIO
            // This value is the rail's top/card gap only. The footer remains a
            // distinct layout region in SidePasteboardContentView.
            val sideSearchPaddingSize: Dp =
                sideSearchWindowHeight * SIDE_SEARCH_RAIL_GAP_RATIO
            val sideSearchFooterHeight: Dp =
                sideSearchWindowHeight * SIDE_SEARCH_FOOTER_HEIGHT_RATIO

            // --- Bubble Window ---
            val bubbleBodySize = DpSize(480.dp, 360.dp)
            val bubbleCornerRadius: Dp = 12.dp
            val bubbleTailWidth: Dp = 24.dp
            val bubbleTailHeight: Dp = 12.dp

            // Direction B uses compact 4:3-ish cards so the bottom shelf shows
            // more history without making previews square or center-palette-like.
            val sidePasteSize =
                run {
                    val height =
                        sideSearchWindowHeight -
                            sideSearchTopBarHeight -
                            sideSearchPaddingSize -
                            sideSearchFooterHeight
                    DpSize(width = height * SIDE_PASTE_ASPECT_RATIO, height = height)
                }

            val sideTitleHeight: Dp = sidePasteSize.height * SIDE_TITLE_HEIGHT_RATIO

            val sidePasteContentSize =
                DpSize(
                    width = sidePasteSize.width,
                    height = sidePasteSize.height - sideTitleHeight,
                )

            // --- Build and return the object ---
            return DesktopAppSizeValue(
                // Base properties
                mainWindowSize = mainWindowSize,
                mainPasteSize = mainPasteSize,
                deviceHeight = deviceHeight,
                dialogWidth = dialogWidth,
                settingsItemHeight = settingsItemHeight,
                notificationViewMinWidth = notificationViewMinWidth,
                notificationViewMaxWidth = notificationViewMaxWidth,
                tokenViewWidth = tokenViewWidth,
                // Desktop specific properties
                mainMenuSize = mainMenuSize,
                mainContentSize = mainContentSize,
                windowDecorationHeight = windowDecorationHeight,
                sidePasteContentSize = sidePasteContentSize,
                sidePasteSize = sidePasteSize,
                sideSearchTopBarHeight = sideSearchTopBarHeight,
                sideSearchPaddingSize = sideSearchPaddingSize,
                sideSearchFooterHeight = sideSearchFooterHeight,
                sideSearchWindowHeight = sideSearchWindowHeight,
                sideTitleHeight = sideTitleHeight,
                // Bubble window
                bubbleBodySize = bubbleBodySize,
                bubbleCornerRadius = bubbleCornerRadius,
                bubbleTailWidth = bubbleTailWidth,
                bubbleTailHeight = bubbleTailHeight,
            )
        }
    }

    private val initAppSizeValue = createAppSizeValue(configManager.config.value.searchWindowHeight)

    private val _appSizeValue: MutableStateFlow<DesktopAppSizeValue> = MutableStateFlow(initAppSizeValue)

    override val appSizeValue: StateFlow<DesktopAppSizeValue> = _appSizeValue

    init {
        ioCoroutineDispatcher.launch {
            configManager.config
                .map { it.searchWindowHeight }
                .distinctUntilChanged()
                .collect { searchWindowHeight ->
                    _appSizeValue.value = createAppSizeValue(searchWindowHeight)
                }
        }
    }

    /**
     * Synchronously applies a transient search window height (not persisted), so the
     * appearance settings can live-preview the window while the slider is dragged.
     * The value is overwritten by the config flow on the next persisted change.
     */
    fun previewSearchWindowHeight(searchWindowHeight: Int) {
        _appSizeValue.value = createAppSizeValue(searchWindowHeight)
    }

    /** Discards any preview value by recomputing sizes from the persisted config. */
    fun clearSearchWindowHeightPreview() {
        _appSizeValue.value = createAppSizeValue(configManager.config.value.searchWindowHeight)
    }

    private var point: Point? = null

    override fun nativeMousePressed(nativeEvent: NativeMouseEvent) {
        point = nativeEvent.point
    }

    override fun getGraphicsDevice(): GraphicsDevice {
        val ge = GraphicsEnvironment.getLocalGraphicsEnvironment()
        val scDevices = ge.screenDevices
        val pointerLocation = runCatching { MouseInfo.getPointerInfo()?.location }.getOrNull()

        pointerLocation?.let { pointer ->
            scDevices.firstOrNull { device -> device.defaultConfiguration.bounds.contains(pointer) }?.let { return it }
        }

        val bounds = ge.defaultScreenDevice.defaultConfiguration.bounds
        return point?.let { nativePoint ->
            scDevices.firstOrNull { device ->
                device.containsNativePoint(nativePoint, bounds.x, bounds.y)
            }
        } ?: ge.defaultScreenDevice
    }

    override fun getMainWindowState(): WindowState =
        WindowState(
            isMinimized = false,
            size = getClampedSettingsWindowSize(),
            position = WindowPosition(Alignment.Center),
        )

    fun getClampedMainWindowSize(): DpSize {
        val designSize = _appSizeValue.value.mainWindowSize
        return getUsableScreenSize()
            ?.let { clampMainWindowSize(designSize, it) }
            ?: designSize
    }

    fun getClampedSettingsWindowSize(): DpSize {
        val designSize =
            when {
                platform.isWindows() -> WINDOWS_SETTINGS_WINDOW_SIZE
                platform.isLinux() -> LINUX_SETTINGS_WINDOW_SIZE
                else -> SETTINGS_WINDOW_SIZE
            }
        return getUsableScreenSize()
            ?.let { clampWorkspaceWindowSize(designSize, it) }
            ?: designSize
    }

    // The main window is centered via WindowPosition(Alignment.Center), which
    // resolves against the default screen, so the clamp uses the same screen.
    private fun getUsableScreenSize(): DpSize? =
        runCatching {
            val device =
                GraphicsEnvironment
                    .getLocalGraphicsEnvironment()
                    .defaultScreenDevice
            val usableBounds = resolveDeviceUsableBounds(device)
            DpSize(
                width = usableBounds.width.dp,
                height = usableBounds.height.dp,
            )
        }.getOrNull()

    private fun resolveDeviceUsableBounds(graphicsDevice: GraphicsDevice): Rectangle {
        val configuration = graphicsDevice.defaultConfiguration
        val screenBounds = configuration.bounds
        val transform = runCatching { configuration.defaultTransform }.getOrNull()
        val displayMode = runCatching { graphicsDevice.displayMode }.getOrNull()
        val rawInsets =
            runCatching {
                Toolkit.getDefaultToolkit().getScreenInsets(configuration)
            }.getOrDefault(
                Insets(0, 0, 0, 0),
            )
        return resolveSearchUsableBounds(
            screenBounds = screenBounds,
            rawInsets = rawInsets,
            displayModeWidth = displayMode?.width ?: screenBounds.width,
            displayModeHeight = displayMode?.height ?: screenBounds.height,
            scaleX = transform?.scaleX ?: 1.0,
            scaleY = transform?.scaleY ?: 1.0,
            isLinux = platform.isLinux(),
            isWayland = WaylandSession.enabled,
        )
    }

    @Volatile
    var lastSearchUsableTopY: Dp = 0.dp
        private set

    @Volatile
    var lastSearchUsableBounds: Rectangle = Rectangle(0, 0, 0, 0)
        private set

    override fun getSearchWindowState(init: Boolean): WindowState {
        val graphicsDevice = getGraphicsDevice()
        val usableBounds = resolveDeviceUsableBounds(graphicsDevice)
        lastSearchUsableTopY = usableBounds.y.dp
        lastSearchUsableBounds = Rectangle(usableBounds)
        val requestedHeight =
            _appSizeValue.value.sideSearchWindowHeight.value
                .toInt()
        val sideSearchWindowHeight =
            if (init) {
                requestedHeight
            } else {
                clampSearchWindowHeight(requestedHeight, usableBounds.height)
            }
        val bounds =
            searchShelfBounds(
                usableBounds,
                sideSearchWindowHeight,
                init,
            )
        return WindowState(
            placement = WindowPlacement.Floating,
            position = WindowPosition(bounds.x.dp, bounds.y.dp),
            size = DpSize(width = bounds.width.dp, height = bounds.height.dp),
        )
    }

    fun getPinPushEndPadding(): Dp =
        if (platform.isMacos()) {
            // Native Window has no Jewel leftInset compensation, so this is the
            // pin button's distance to the window's right edge directly.
            medium
        } else if (platform.isWindows()) {
            medium
        } else {
            small3X
        }
}

class DesktopAppSizeValue(
    override val mainWindowSize: DpSize,
    override val mainPasteSize: DpSize,
    override val deviceHeight: Dp,
    override val dialogWidth: Dp,
    override val settingsItemHeight: Dp,
    override val notificationViewMinWidth: Dp,
    override val notificationViewMaxWidth: Dp,
    override val tokenViewWidth: Dp,
    val mainMenuSize: DpSize,
    val mainContentSize: DpSize,
    val windowDecorationHeight: Dp,
    val sidePasteContentSize: DpSize,
    val sidePasteSize: DpSize,
    val sideSearchTopBarHeight: Dp,
    val sideSearchPaddingSize: Dp,
    val sideSearchFooterHeight: Dp,
    val sideSearchWindowHeight: Dp,
    val sideTitleHeight: Dp,
    val bubbleBodySize: DpSize,
    val bubbleCornerRadius: Dp,
    val bubbleTailWidth: Dp,
    val bubbleTailHeight: Dp,
) : AppSizeValue(
        mainWindowSize,
        mainPasteSize,
        deviceHeight,
        dialogWidth,
        settingsItemHeight,
        notificationViewMinWidth,
        notificationViewMaxWidth,
        tokenViewWidth,
    )
