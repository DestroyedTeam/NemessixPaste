package com.destroyedteam.nemessixpaste.listener

import com.destroyedteam.nemessixpaste.app.DesktopAppLaunchState
import com.destroyedteam.nemessixpaste.notification.MessageType
import com.destroyedteam.nemessixpaste.notification.NotificationManager
import com.destroyedteam.nemessixpaste.utils.getSystemProperty
import com.github.kwhat.jnativehook.GlobalScreen
import com.github.kwhat.jnativehook.NativeHookException
import com.github.kwhat.jnativehook.NativeHookException.DARWIN_AXAPI_DISABLED
import com.github.kwhat.jnativehook.dispatcher.VoidDispatchService
import com.github.kwhat.jnativehook.keyboard.NativeKeyListener
import com.github.kwhat.jnativehook.mouse.NativeMouseListener
import io.github.oshai.kotlinlogging.KotlinLogging

class DesktopGlobalListener(
    private val appLaunchState: DesktopAppLaunchState,
    private val shortcutKeysListener: NativeKeyListener,
    private val mouseListener: NativeMouseListener,
    private val notificationManager: NotificationManager,
) : GlobalListener {

    private val logger = KotlinLogging.logger {}

    private val systemProperty = getSystemProperty()

    override fun isRegistered(): Boolean = GlobalScreen.isNativeHookRegistered()

    override fun start() {
        if (systemProperty.get("globalListener", false.toString()).toBoolean()) {
            runCatching {
                if (appLaunchState.accessibilityPermissions && !isRegistered()) {
                    // JNativeHook only copies its private propagation flag back to the
                    // native event after listener dispatch returns.  The default
                    // asynchronous dispatcher returns too early, so an exclusive
                    // shortcut such as Shift+Cmd+V leaks Cmd+V to the foreground app.
                    // Inline dispatch keeps the hook callback synchronous; our listener
                    // performs only constant-time matching and queues UI work elsewhere.
                    GlobalScreen.setEventDispatcher(VoidDispatchService())
                    GlobalScreen.registerNativeHook()
                    GlobalScreen.addNativeKeyListener(shortcutKeysListener)
                    GlobalScreen.addNativeMouseListener(mouseListener)
                } else {
                    grantAccessibilityPermissions()
                }
            }.onFailure { e ->
                if (e is NativeHookException) {
                    if (e.code == DARWIN_AXAPI_DISABLED) {
                        grantAccessibilityPermissions()
                    } else {
                        notificationManager.sendNotification(
                            title = { it.getText("failed_to_register_keyboard_listener") },
                            message = { "${it.getText("error_Code")} ${e.code}" },
                            messageType = MessageType.Error,
                        )
                    }
                }
                logger.error(e) { "There was a problem registering the native hook" }
            }
        }
    }

    private fun grantAccessibilityPermissions() {
        appLaunchState.accessibilityPermissions = false
    }

    override fun stop() {
        if (systemProperty.get("globalListener", false.toString()).toBoolean()) {
            runCatching {
                if (isRegistered()) {
                    GlobalScreen.removeNativeKeyListener(shortcutKeysListener)
                    GlobalScreen.removeNativeMouseListener(mouseListener)
                    GlobalScreen.unregisterNativeHook()
                }
            }.onFailure { e ->
                logger.error(e) { "There was a problem unregistering the native hook" }
            }
        }
    }
}
