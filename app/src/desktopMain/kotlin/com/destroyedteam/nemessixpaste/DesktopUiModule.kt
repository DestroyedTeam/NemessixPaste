package com.destroyedteam.nemessixpaste

import coil3.PlatformContext
import com.destroyedteam.nemessixpaste.app.AppExitService
import com.destroyedteam.nemessixpaste.app.AppFileChooser
import com.destroyedteam.nemessixpaste.app.AppSize
import com.destroyedteam.nemessixpaste.app.AppTokenApi
import com.destroyedteam.nemessixpaste.app.AppWindowManager
import com.destroyedteam.nemessixpaste.app.DesktopAppFileChooser
import com.destroyedteam.nemessixpaste.app.DesktopAppSize
import com.destroyedteam.nemessixpaste.app.DesktopAppTokenService
import com.destroyedteam.nemessixpaste.app.DesktopAppWindowManager
import com.destroyedteam.nemessixpaste.app.DesktopRatingPromptManager
import com.destroyedteam.nemessixpaste.app.DesktopUserAttentionService
import com.destroyedteam.nemessixpaste.app.RatingPromptManager
import com.destroyedteam.nemessixpaste.app.UserAttentionService
import com.destroyedteam.nemessixpaste.app.getDesktopAppWindowManager
import com.destroyedteam.nemessixpaste.i18n.DesktopGlobalCopywriter
import com.destroyedteam.nemessixpaste.i18n.GlobalCopywriter
import com.destroyedteam.nemessixpaste.image.DesktopIconColorExtractor
import com.destroyedteam.nemessixpaste.image.coil.AppSourceIconTransformer
import com.destroyedteam.nemessixpaste.image.coil.DefaultAppSourceIconTransformer
import com.destroyedteam.nemessixpaste.listener.ActiveGraphicsDevice
import com.destroyedteam.nemessixpaste.listener.DesktopGlobalListener
import com.destroyedteam.nemessixpaste.listener.DesktopShortKeysAction
import com.destroyedteam.nemessixpaste.listener.DesktopShortcutKeys
import com.destroyedteam.nemessixpaste.listener.DesktopShortcutKeysListener
import com.destroyedteam.nemessixpaste.listener.DesktopShortcutKeysLoader
import com.destroyedteam.nemessixpaste.listener.GlobalListener
import com.destroyedteam.nemessixpaste.listener.ShortcutKeys
import com.destroyedteam.nemessixpaste.listener.ShortcutKeysAction
import com.destroyedteam.nemessixpaste.listener.ShortcutKeysListener
import com.destroyedteam.nemessixpaste.listener.ShortcutKeysLoader
import com.destroyedteam.nemessixpaste.notification.NotificationManager
import com.destroyedteam.nemessixpaste.path.AppPathProvider
import com.destroyedteam.nemessixpaste.platform.linux.portal.WaylandGlobalListener
import com.destroyedteam.nemessixpaste.platform.linux.portal.WaylandKeyboardPaste
import com.destroyedteam.nemessixpaste.platform.linux.portal.WaylandLocalListener
import com.destroyedteam.nemessixpaste.platform.linux.portal.WaylandSession
import com.destroyedteam.nemessixpaste.sound.DesktopSoundService
import com.destroyedteam.nemessixpaste.sound.SoundService
import com.destroyedteam.nemessixpaste.sync.TokenCache
import com.destroyedteam.nemessixpaste.sync.TokenCacheApi
import com.destroyedteam.nemessixpaste.ui.DesktopScreenProvider
import com.destroyedteam.nemessixpaste.ui.NavigationManager
import com.destroyedteam.nemessixpaste.ui.ScreenProvider
import com.destroyedteam.nemessixpaste.ui.base.DesktopNotificationManager
import com.destroyedteam.nemessixpaste.ui.base.DesktopUISupport
import com.destroyedteam.nemessixpaste.ui.base.MenuHelper
import com.destroyedteam.nemessixpaste.ui.base.SmartImageDisplayStrategy
import com.destroyedteam.nemessixpaste.ui.base.UISupport
import com.destroyedteam.nemessixpaste.ui.devices.DesktopDeviceScopeFactory
import com.destroyedteam.nemessixpaste.ui.devices.DesktopSyncScopeFactory
import com.destroyedteam.nemessixpaste.ui.devices.DeviceScopeFactory
import com.destroyedteam.nemessixpaste.ui.devices.SyncScopeFactory
import com.destroyedteam.nemessixpaste.ui.settings.DesktopStoragePathManager
import com.destroyedteam.nemessixpaste.ui.settings.StoragePathManager
import com.destroyedteam.nemessixpaste.ui.theme.DesktopReducedMotionDetector
import com.destroyedteam.nemessixpaste.ui.theme.DesktopReducedMotionPreferenceReader
import com.destroyedteam.nemessixpaste.ui.theme.DesktopThemeDetector
import com.destroyedteam.nemessixpaste.ui.theme.ReducedMotionPreferenceReader
import com.destroyedteam.nemessixpaste.ui.theme.SystemContrastSource
import com.destroyedteam.nemessixpaste.ui.theme.SystemDarkSource
import com.destroyedteam.nemessixpaste.ui.theme.ThemeDetector
import com.destroyedteam.nemessixpaste.ui.theme.createDesktopSystemContrastSource
import com.destroyedteam.nemessixpaste.ui.theme.createDesktopSystemDarkSource
import com.github.kwhat.jnativehook.keyboard.NativeKeyListener
import com.github.kwhat.jnativehook.mouse.NativeMouseListener
import org.koin.core.module.Module
import org.koin.dsl.module

fun desktopUiModule(): Module =
    module {
        // region App & window
        single<AppFileChooser> { DesktopAppFileChooser(get()) }
        single<AppSize> { get<DesktopAppSize>() }
        single<AppTokenApi> { DesktopAppTokenService(get(), lazy { get<NavigationManager>() }) }
        single<AppWindowManager> { get<DesktopAppWindowManager>() }
        single<DesktopAppSize> { DesktopAppSize(get(), get()) }
        single<DesktopAppWindowManager> {
            getDesktopAppWindowManager(
                get(),
                get(),
                lazy { get() },
                lazy { get() },
                lazy { get() },
                lazy { get() },
                get(),
                get(),
                lazyWaylandKeyboard = lazy { get<WaylandKeyboardPaste>() },
            ).also { manager -> get<AppExitService>().beforeExitList.add { manager.close() } }
        }
        single<RatingPromptManager> { DesktopRatingPromptManager() }
        single<UserAttentionService> { DesktopUserAttentionService(get<DesktopAppWindowManager>()) }
        // endregion

        // region Input & listeners
        single<ActiveGraphicsDevice> { get<DesktopAppSize>() }
        single<DesktopShortcutKeysListener> {
            DesktopShortcutKeysListener(get(), get(), portalShortcuts = WaylandSession.enabled)
        }
        single<GlobalListener> {
            if (WaylandSession.enabled) {
                WaylandGlobalListener(WaylandLocalListener(get()), get(), get(), get(), get(), get())
            } else {
                DesktopGlobalListener(get(), get(), get(), get())
            }
        }
        single<NativeKeyListener> { get<DesktopShortcutKeysListener>() }
        single<NativeMouseListener> { get<DesktopAppSize>() }
        single<ShortcutKeys> { DesktopShortcutKeys(get(), get(), get()) }
        single<ShortcutKeysAction> {
            DesktopShortKeysAction(get(), get(), get(), get(), get(), get(), get())
        }
        single<ShortcutKeysListener> { get<DesktopShortcutKeysListener>() }
        single<ShortcutKeysLoader> { DesktopShortcutKeysLoader(get(), get()) }
        single<WaylandKeyboardPaste> {
            WaylandKeyboardPaste(get<AppPathProvider>(), get())
        }
        // endregion

        // region UI screens & navigation
        single<DesktopScreenProvider> { DesktopScreenProvider(get(), get(), get(), get(), get(), get()) }
        single<DeviceScopeFactory> { DesktopDeviceScopeFactory() }
        single<GlobalCopywriter> {
            DesktopGlobalCopywriter(get(), lazy { get() }, get()).also { owner ->
                get<AppExitService>().beforeExitList.add { owner.close() }
            }
        }
        single<MenuHelper> { MenuHelper(get(), get(), get(), get(), get(), get()) }
        single<NavigationManager> { get<DesktopScreenProvider>() }
        single<ScreenProvider> { get<DesktopScreenProvider>() }
        single<SmartImageDisplayStrategy> { SmartImageDisplayStrategy() }
        single<StoragePathManager> { DesktopStoragePathManager() }
        single<SyncScopeFactory> { DesktopSyncScopeFactory() }
        single<SystemContrastSource> {
            createDesktopSystemContrastSource(get()).also { source ->
                if (source is AutoCloseable) get<AppExitService>().beforeExitList.add { source.close() }
            }
        }
        single<SystemDarkSource> {
            createDesktopSystemDarkSource(get()).also { source ->
                if (source is AutoCloseable) get<AppExitService>().beforeExitList.add { source.close() }
            }
        }
        single<ThemeDetector> {
            DesktopThemeDetector(get(), get(), get()).also { owner ->
                get<AppExitService>().beforeExitList.add { owner.close() }
            }
        }
        single<ReducedMotionPreferenceReader> { DesktopReducedMotionPreferenceReader(get()) }
        single { DesktopReducedMotionDetector(get()) }
        single<UISupport> {
            DesktopUISupport(
                get(),
                get(),
                get(),
                get(),
                get(),
                get(),
                get<DesktopAppWindowManager>(),
            )
        }
        // endregion

        // region Misc
        single<AppSourceIconTransformer> { DefaultAppSourceIconTransformer }
        single<DesktopIconColorExtractor> { DesktopIconColorExtractor(get()) }
        single<NotificationManager> { DesktopNotificationManager(get(), get(), get(), get()) }
        single<PlatformContext> { PlatformContext.INSTANCE }
        single<SoundService> { DesktopSoundService(get()) }
        single<TokenCacheApi> { TokenCache }
        // endregion
    }
