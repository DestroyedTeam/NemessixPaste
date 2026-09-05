package com.destroyedteam.nemessixpaste.headless

import coil3.PlatformContext
import com.destroyedteam.nemessixpaste.app.AppTokenApi
import com.destroyedteam.nemessixpaste.app.AppWindowManager
import com.destroyedteam.nemessixpaste.app.DesktopRatingPromptManager
import com.destroyedteam.nemessixpaste.app.RatingPromptManager
import com.destroyedteam.nemessixpaste.app.UserAttentionService
import com.destroyedteam.nemessixpaste.i18n.DesktopGlobalCopywriter
import com.destroyedteam.nemessixpaste.i18n.GlobalCopywriter
import com.destroyedteam.nemessixpaste.notification.NotificationManager
import com.destroyedteam.nemessixpaste.sound.SoundService
import com.destroyedteam.nemessixpaste.sync.TokenCache
import com.destroyedteam.nemessixpaste.sync.TokenCacheApi
import com.destroyedteam.nemessixpaste.ui.base.UISupport
import org.koin.dsl.module

fun headlessUiModule() =
    module {
        single<AppTokenApi> { HeadlessAppTokenService() }
        single<AppWindowManager> { HeadlessAppWindowManager() }
        single<GlobalCopywriter> { DesktopGlobalCopywriter(get(), lazy { get() }, get()) }
        single<NotificationManager> { HeadlessNotificationManager(get()) }
        // The coil ImageLoader/MemoryCache singles in desktopAppModule resolve
        // PlatformContext, which is otherwise only bound by uiModule; without this
        // binding any lazy resolution of them in headless mode crashes with
        // NoDefinitionFoundException.
        single<PlatformContext> { PlatformContext.INSTANCE }
        single<RatingPromptManager> { DesktopRatingPromptManager() }
        single<SoundService> { HeadlessSoundService() }
        single<TokenCacheApi> { TokenCache }
        single<UISupport> { HeadlessUISupport(get()) }
        single<UserAttentionService> { HeadlessUserAttentionService() }
    }

fun headlessViewModelModule() = module {}
