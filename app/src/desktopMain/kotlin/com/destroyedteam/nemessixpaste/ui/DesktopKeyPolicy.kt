package com.destroyedteam.nemessixpaste.ui

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.nativeKeyCode
import java.awt.event.KeyEvent.VK_ENTER

// AWT can report the macOS keypad Enter as VK_ENTER with KEY_LOCATION_UNKNOWN.
internal fun isEnterOrNumpadEnterKey(key: Key): Boolean =
    key == Key.Enter || key == Key.NumPadEnter || key.nativeKeyCode == VK_ENTER
