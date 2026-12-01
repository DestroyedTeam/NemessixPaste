package com.destroyedteam.nemessixpaste.platform.linux.portal

import com.destroyedteam.nemessixpaste.listener.DesktopShortcutKeysListener
import com.destroyedteam.nemessixpaste.listener.GlobalListener
import com.destroyedteam.nemessixpaste.listener.LinuxKeyboardKeys
import com.github.kwhat.jnativehook.keyboard.NativeKeyEvent
import java.awt.KeyEventDispatcher
import java.awt.KeyboardFocusManager
import java.awt.event.KeyEvent

/** Local editing/Escape without starting an X11-wide native hook on Wayland. */
internal class WaylandLocalListener(
    private val listener: DesktopShortcutKeysListener,
) : GlobalListener {
    private var registered = false
    private val dispatcher = KeyEventDispatcher(::dispatchLocalEvent)

    internal fun dispatchLocalEvent(event: KeyEvent): Boolean {
        if (listener.editShortcutKeysMode || event.keyCode == KeyEvent.VK_ESCAPE) {
            localNativeEvent(event)?.let { native ->
                when (event.id) {
                    KeyEvent.KEY_PRESSED -> listener.nativeKeyPressed(native)
                    KeyEvent.KEY_RELEASED -> listener.nativeKeyReleased(native)
                }
            }
        }
        return false
    }

    override fun isRegistered(): Boolean = registered

    override fun start() {
        if (!registered) {
            KeyboardFocusManager.getCurrentKeyboardFocusManager().addKeyEventDispatcher(dispatcher)
            registered = true
        }
    }

    override fun stop() {
        if (registered) {
            KeyboardFocusManager.getCurrentKeyboardFocusManager().removeKeyEventDispatcher(dispatcher)
            registered = false
        }
    }
}

private val localKeys by lazy {
    val special =
        mapOf(
            "Enter" to KeyEvent.VK_ENTER,
            "Esc" to KeyEvent.VK_ESCAPE,
            "⌫" to KeyEvent.VK_BACK_SPACE,
            "Delete" to KeyEvent.VK_DELETE,
            "Tab" to KeyEvent.VK_TAB,
            "Space" to KeyEvent.VK_SPACE,
            "Ctrl" to KeyEvent.VK_CONTROL,
            "Alt" to KeyEvent.VK_ALT,
            "Shift" to KeyEvent.VK_SHIFT,
            "Super" to KeyEvent.VK_META,
            "↑" to KeyEvent.VK_UP,
            "↓" to KeyEvent.VK_DOWN,
            "←" to KeyEvent.VK_LEFT,
            "→" to KeyEvent.VK_RIGHT,
        )
    LinuxKeyboardKeys.allKeys.values
        .mapNotNull { key ->
            val code =
                special[key.name] ?: when {
                    key.name.matches(
                        Regex("F([1-9]|1[0-9]|20)"),
                    ) -> KeyEvent::class.java.getField("VK_${key.name}").getInt(null)
                    key.name.length == 1 -> KeyEvent.getExtendedKeyCodeForChar(key.name.single().code)
                    else -> null
                }
            code?.let { it to key }
        }.toMap()
}

internal fun localNativeEvent(event: KeyEvent): NativeKeyEvent? {
    val key = localKeys[event.keyCode] ?: return null
    var modifiers = 0
    if (event.isControlDown) modifiers = modifiers or NativeKeyEvent.CTRL_MASK
    if (event.isAltDown) modifiers = modifiers or NativeKeyEvent.ALT_MASK
    if (event.isShiftDown) modifiers = modifiers or NativeKeyEvent.SHIFT_MASK
    if (event.isMetaDown) modifiers = modifiers or NativeKeyEvent.META_MASK
    val eventId =
        when (event.id) {
            KeyEvent.KEY_PRESSED -> NativeKeyEvent.NATIVE_KEY_PRESSED
            KeyEvent.KEY_RELEASED -> NativeKeyEvent.NATIVE_KEY_RELEASED
            else -> return null
        }
    return NativeKeyEvent(eventId, modifiers, key.rawCode, key.code, event.keyChar)
}
