package com.destroyedteam.nemessixpaste.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.unit.dp

/** Geometry tokens owned by the desktop recall shelf's frozen Direction B contract. */
object SearchShelfShapes {
    val destination = RoundedCornerShape(13.dp)
    val searchField = RoundedCornerShape(10.dp)
    val commandControl = RoundedCornerShape(8.dp)
    val card = RoundedCornerShape(14.dp)
}

object SearchShelfStrokes {
    val cardDefault = 1.dp
    val cardSelected = 3.dp
    val cardFocused = 3.dp
}
