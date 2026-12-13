package com.destroyedteam.nemessixpaste.utils

import java.awt.GraphicsDevice
import java.awt.Point
import java.awt.Rectangle
import kotlin.math.abs
import kotlin.math.roundToInt

// In Linux, the coordinates of the upper left corner of the main screen may not be (0, 0)
// so we need to subtract the main screen coordinates to calculate the relative position.
// On HiDPI screens, defaultConfiguration.bounds is in AWT user space while displayMode and
// JNativeHook mouse coordinates are in physical pixels; normalize both into one coordinate space.
internal fun containsNativePointInBounds(
    point: Point,
    bounds: Rectangle,
    displayModeWidth: Int,
    displayModeHeight: Int,
    scaleX: Double = 1.0,
    scaleY: Double = 1.0,
    defaultX: Int = 0,
    defaultY: Int = 0,
): Boolean {
    val safeScaleX = if (scaleX.isFinite() && scaleX > 0.0) scaleX else 1.0
    val safeScaleY = if (scaleY.isFinite() && scaleY > 0.0) scaleY else 1.0

    val xBoundsAreLogical =
        displayModeWidth > 0 &&
            safeScaleX > 1.05 &&
            abs(bounds.width * safeScaleX - displayModeWidth) <= abs(bounds.width - displayModeWidth)
    val yBoundsAreLogical =
        displayModeHeight > 0 &&
            safeScaleY > 1.05 &&
            abs(bounds.height * safeScaleY - displayModeHeight) <= abs(bounds.height - displayModeHeight)

    val topX =
        if (xBoundsAreLogical) {
            ((bounds.x - defaultX) * safeScaleX).roundToInt()
        } else {
            bounds.x - defaultX
        }
    val topY =
        if (yBoundsAreLogical) {
            ((bounds.y - defaultY) * safeScaleY).roundToInt()
        } else {
            bounds.y - defaultY
        }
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
): Boolean {
    val config = this.defaultConfiguration
    val bounds = config.bounds
    val transform = runCatching { config.defaultTransform }.getOrNull()
    val mode = runCatching { this.displayMode }.getOrNull()
    return containsNativePointInBounds(
        point = point,
        bounds = bounds,
        displayModeWidth = mode?.width ?: bounds.width,
        displayModeHeight = mode?.height ?: bounds.height,
        scaleX = transform?.scaleX ?: 1.0,
        scaleY = transform?.scaleY ?: 1.0,
        defaultX = defaultX,
        defaultY = defaultY,
    )
}
