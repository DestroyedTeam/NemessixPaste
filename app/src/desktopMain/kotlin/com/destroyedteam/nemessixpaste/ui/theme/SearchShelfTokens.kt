package com.destroyedteam.nemessixpaste.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Geometry tokens owned by the desktop recall shelf's frozen Direction B contract. */
object SearchShelfShapes {
    // Matches the existing native macOS material's 22-point outer radius.
    val window = RoundedCornerShape(22.dp)
    val destination = RoundedCornerShape(13.dp)
    val searchField = RoundedCornerShape(10.dp)
    val commandControl = RoundedCornerShape(8.dp)
    val card = RoundedCornerShape(14.dp)

    /**
     * Platform-adapted top corner radius for the bottom-docked recall shelf.
     * Every desktop OS keeps rounded top corners matching its native chrome
     * language (macOS 22dp, Windows 11 DWM 8dp, Linux 16dp) and never drops to 0dp.
     */
    fun windowCornerRadius(target: String): Dp =
        when (target) {
            "macos" -> 22.dp
            "windows" -> 8.dp
            else -> 16.dp
        }

    fun windowForTarget(target: String): RoundedCornerShape {
        val top = windowCornerRadius(target)
        return RoundedCornerShape(topStart = top, topEnd = top, bottomStart = 0.dp, bottomEnd = 0.dp)
    }
}

object SearchShelfStrokes {
    val cardDefault = 1.dp
    val cardSelected = 3.dp
    val cardFocused = 3.dp
}
