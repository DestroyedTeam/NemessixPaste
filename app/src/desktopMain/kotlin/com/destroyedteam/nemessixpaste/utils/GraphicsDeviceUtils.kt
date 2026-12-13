package com.destroyedteam.nemessixpaste.utils

import java.awt.GraphicsDevice
import java.awt.Point
import java.awt.Rectangle
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Determines the scale factor needed to convert an AWT logical offset delta (`bounds.x - defaultX`)
 * into the native coordinate space reported by JNativeHook for a given primary display.
 *
 * - On macOS Retina, `CGraphicsDevice.getDisplayMode()` returns logical points (`boundsSpan ==
 *   displayModeSpan`), matching `CGEventGetLocation`, so the offset scale is `1.0`.
 * - On mixed-DPI multi-monitor setups (e.g. primary 100% + secondary 200%), the secondary display's
 *   origin offset relative to the primary monitor is determined by the primary display's scale,
 *   NOT the secondary display's own scale.
 */
internal fun resolveNativeOffsetScale(
    boundsSpan: Int,
    displayModeSpan: Int,
    scale: Double,
): Double {
    val safeScale = if (scale.isFinite() && scale > 0.0) scale else 1.0
    if (displayModeSpan <= 0 || safeScale <= 1.05) return 1.0
    val boundsAreLogicalForPhysicalMode =
        abs(boundsSpan * safeScale - displayModeSpan) < abs(boundsSpan - displayModeSpan)
    return if (boundsAreLogicalForPhysicalMode) safeScale else 1.0
}

// In Linux, the coordinates of the upper left corner of the main screen may not be (0, 0)
// so we need to subtract the main screen coordinates to calculate the relative position.
// On mixed-DPI displays, scale the cross-monitor offset using the primary display's native offset
// scale (`defaultOffsetScaleX/Y`) rather than the secondary monitor's own scale factor.
internal fun containsNativePointInBounds(
    point: Point,
    bounds: Rectangle,
    displayModeWidth: Int,
    displayModeHeight: Int,
    defaultX: Int = 0,
    defaultY: Int = 0,
    defaultOffsetScaleX: Double = 1.0,
    defaultOffsetScaleY: Double = 1.0,
): Boolean {
    val safeOffsetScaleX = if (defaultOffsetScaleX.isFinite() && defaultOffsetScaleX > 0.0) defaultOffsetScaleX else 1.0
    val safeOffsetScaleY = if (defaultOffsetScaleY.isFinite() && defaultOffsetScaleY > 0.0) defaultOffsetScaleY else 1.0

    val topX = ((bounds.x - defaultX) * safeOffsetScaleX).roundToInt()
    val topY = ((bounds.y - defaultY) * safeOffsetScaleY).roundToInt()
    val width = if (displayModeWidth > 0) displayModeWidth else bounds.width
    val height = if (displayModeHeight > 0) displayModeHeight else bounds.height

    return point.x >= topX &&
        point.x <= topX + width &&
        point.y >= topY &&
        point.y <= topY + height
}

fun GraphicsDevice.contains(
    point: Point,
    defaultX: Int = 0,
    defaultY: Int = 0,
    defaultOffsetScaleX: Double = 1.0,
    defaultOffsetScaleY: Double = 1.0,
): Boolean {
    val bounds = this.defaultConfiguration.bounds
    val mode = runCatching { this.displayMode }.getOrNull()
    return containsNativePointInBounds(
        point = point,
        bounds = bounds,
        displayModeWidth = mode?.width ?: bounds.width,
        displayModeHeight = mode?.height ?: bounds.height,
        defaultX = defaultX,
        defaultY = defaultY,
        defaultOffsetScaleX = defaultOffsetScaleX,
        defaultOffsetScaleY = defaultOffsetScaleY,
    )
}
