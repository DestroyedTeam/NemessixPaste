package com.destroyedteam.nemessixpaste

import coil3.ImageLoader
import coil3.PlatformContext
import coil3.memory.MemoryCache
import com.destroyedteam.nemessixpaste.app.AppControl
import com.destroyedteam.nemessixpaste.app.AppEnv
import com.destroyedteam.nemessixpaste.app.AppExitService
import com.destroyedteam.nemessixpaste.app.AppInfo
import com.destroyedteam.nemessixpaste.app.AppInfoFactory
import com.destroyedteam.nemessixpaste.app.AppLaunchState
import com.destroyedteam.nemessixpaste.app.AppLock
import com.destroyedteam.nemessixpaste.app.AppRestartService
import com.destroyedteam.nemessixpaste.app.AppStartUpService
import com.destroyedteam.nemessixpaste.app.AppUpdateService
import com.destroyedteam.nemessixpaste.app.AppUrls
import com.destroyedteam.nemessixpaste.app.ChangelogService
import com.destroyedteam.nemessixpaste.app.DesktopAppControl
import com.destroyedteam.nemessixpaste.app.DesktopAppExitService
import com.destroyedteam.nemessixpaste.app.DesktopAppInfoFactory
import com.destroyedteam.nemessixpaste.app.DesktopAppLaunch
import com.destroyedteam.nemessixpaste.app.DesktopAppLaunchState
import com.destroyedteam.nemessixpaste.app.DesktopAppRestartService
import com.destroyedteam.nemessixpaste.app.DesktopAppStartUpService
import com.destroyedteam.nemessixpaste.app.DesktopAppUpdateService
import com.destroyedteam.nemessixpaste.app.DesktopAppUrls
import com.destroyedteam.nemessixpaste.app.DesktopPidFileService
import com.destroyedteam.nemessixpaste.app.EndpointInfoFactory
import com.destroyedteam.nemessixpaste.app.NativeMessagingHostService
import com.destroyedteam.nemessixpaste.app.NemessixPasteWebService
import com.destroyedteam.nemessixpaste.app.UpdateMetadataFetcher
import com.destroyedteam.nemessixpaste.app.WindowsZipUpdater
import com.destroyedteam.nemessixpaste.cli.CliSymlinkService
import com.destroyedteam.nemessixpaste.cli.JnaWindowsUserPathManager
import com.destroyedteam.nemessixpaste.config.AppMetadataRepository
import com.destroyedteam.nemessixpaste.config.CommonConfigManager
import com.destroyedteam.nemessixpaste.config.DesktopConfigManager
import com.destroyedteam.nemessixpaste.config.DesktopSimpleConfigFactory
import com.destroyedteam.nemessixpaste.config.ReadWriteConfig
import com.destroyedteam.nemessixpaste.config.ReadWritePort
import com.destroyedteam.nemessixpaste.config.SimpleConfigFactory
import com.destroyedteam.nemessixpaste.image.DesktopFileExtLoader
import com.destroyedteam.nemessixpaste.image.DesktopImageHandler
import com.destroyedteam.nemessixpaste.image.DesktopThumbnailLoader
import com.destroyedteam.nemessixpaste.image.DesktopVideoThumbnailLoader
import com.destroyedteam.nemessixpaste.image.FileExtImageLoader
import com.destroyedteam.nemessixpaste.image.ImageHandler
import com.destroyedteam.nemessixpaste.image.ThumbnailLoader
import com.destroyedteam.nemessixpaste.image.VideoThumbnailLoader
import com.destroyedteam.nemessixpaste.image.coil.AppSourceFactory
import com.destroyedteam.nemessixpaste.image.coil.AppSourceKeyer
import com.destroyedteam.nemessixpaste.image.coil.FaviconFactory
import com.destroyedteam.nemessixpaste.image.coil.GenerateImageFactory
import com.destroyedteam.nemessixpaste.image.coil.GenerateImageKeyer
import com.destroyedteam.nemessixpaste.image.coil.ImageKeyer
import com.destroyedteam.nemessixpaste.image.coil.ImageLoaderQualifiers
import com.destroyedteam.nemessixpaste.image.coil.UrlKeyer
import com.destroyedteam.nemessixpaste.image.coil.UserImageFactory
import com.destroyedteam.nemessixpaste.log.NemessixPasteLogger
import com.destroyedteam.nemessixpaste.module.ModuleDownloadManager
import com.destroyedteam.nemessixpaste.module.ModuleManager
import com.destroyedteam.nemessixpaste.net.Server
import com.destroyedteam.nemessixpaste.net.SyncInfoFactory
import com.destroyedteam.nemessixpaste.pairing.v3.PairingCapabilityFlag
import com.destroyedteam.nemessixpaste.paste.CacheManager
import com.destroyedteam.nemessixpaste.paste.DesktopCacheManager
import com.destroyedteam.nemessixpaste.path.AppPathProvider
import com.destroyedteam.nemessixpaste.path.DesktopMigration
import com.destroyedteam.nemessixpaste.path.UserDataPathProvider
import com.destroyedteam.nemessixpaste.path.getPlatformPathProvider
import com.destroyedteam.nemessixpaste.platform.Platform
import com.destroyedteam.nemessixpaste.presist.FilePersist
import com.destroyedteam.nemessixpaste.share.AppShareService
import com.destroyedteam.nemessixpaste.share.DesktopAppShareService
import com.destroyedteam.nemessixpaste.sync.DesktopQRCodeGenerator
import com.destroyedteam.nemessixpaste.sync.QRCodeGenerator
import com.destroyedteam.nemessixpaste.ui.DesktopFontManager
import com.destroyedteam.nemessixpaste.ui.base.FontManager
import com.destroyedteam.nemessixpaste.utils.DesktopLocaleUtils
import com.destroyedteam.nemessixpaste.utils.DeviceUtils
import com.destroyedteam.nemessixpaste.utils.LocaleUtils
import io.github.oshai.kotlinlogging.KLogger
import org.koin.core.module.Module
import org.koin.core.qualifier.named
import org.koin.dsl.module
import java.awt.image.BufferedImage

@Suppress("UNCHECKED_CAST")
fun desktopAppModule(
    appEnv: AppEnv,
    appMetadataRepository: AppMetadataRepository,
    appPathProvider: AppPathProvider,
    configManager: DesktopConfigManager,
    nemessixPasteLogger: NemessixPasteLogger,
    deviceUtils: DeviceUtils,
    klogger: KLogger,
    platform: Platform,
    pairingBackend: DesktopPairingBackend,
): Module =
    module {
        // region App
        single<AppControl> { DesktopAppControl(get()) }
        single<AppEnv> { appEnv }
        single<AppExitService> { DesktopAppExitService }
        single<AppInfo> { get<AppInfoFactory>().createAppInfo() }
        single<AppInfoFactory> { DesktopAppInfoFactory(get(), get()) }
        single<AppLaunchState> { get<DesktopAppLaunchState>() }
        single<AppLock> { get<DesktopAppLaunch>() }
        single<AppRestartService> { DesktopAppRestartService(get(), get()) }
        single<AppStartUpService> { DesktopAppStartUpService(get(), get(), get(), get()) }
        single<AppUpdateService> { DesktopAppUpdateService(get(), get(), get(), get(), get(), get(), get()) }
        single<AppUrls> { DesktopAppUrls }
        single<ChangelogService> { ChangelogService(get()) }
        single<CliSymlinkService> {
            val platform = get<Platform>()
            CliSymlinkService(
                appPathProvider = get(),
                platform = platform,
                windowsUserPath = if (platform.isWindows()) JnaWindowsUserPathManager() else null,
            )
        }
        single<NemessixPasteWebService> { NemessixPasteWebService(get(), get()) }
        single<DesktopAppLaunch> { DesktopAppLaunch(get(), get()) }
        single<DesktopAppLaunchState> { get<DesktopAppLaunch>().launchSync() }
        single<DesktopPidFileService> { DesktopPidFileService(get(), get()) }
        single<EndpointInfoFactory> { EndpointInfoFactory(get(), lazy { get<Server>() }, get()) }
        single<NativeMessagingHostService> { NativeMessagingHostService(get(), get(), get()) }
        single<UpdateMetadataFetcher> { UpdateMetadataFetcher(get()) }
        single<WindowsZipUpdater> { WindowsZipUpdater(get(), get(), get(), get(), get(), get()) }
        // endregion

        // region Config
        single<AppMetadataRepository> { appMetadataRepository }
        single<CommonConfigManager> { configManager as CommonConfigManager }
        single<DesktopConfigManager> { configManager }
        single<DesktopPairingBackend> { pairingBackend }
        single<PairingCapabilityFlag> { pairingBackend.capabilityFlag }
        single<ReadWriteConfig<Int>>(named("readWritePort")) { ReadWritePort(get()) }
        single<SimpleConfigFactory> { DesktopSimpleConfigFactory(get()) }
        // endregion

        // region Image & Coil
        single<FileExtImageLoader> { DesktopFileExtLoader(get(), get(), get()) }
        single<ImageHandler<BufferedImage>> { DesktopImageHandler }
        single<ImageLoader>(ImageLoaderQualifiers.APP_SOURCE) {
            ImageLoader
                .Builder(get<PlatformContext>())
                .components {
                    add(AppSourceFactory(get()))
                        .add(AppSourceKeyer())
                }.memoryCache { get<MemoryCache>() }
                .build()
        }
        single<ImageLoader>(ImageLoaderQualifiers.FAVICON) {
            ImageLoader
                .Builder(get<PlatformContext>())
                .components {
                    add(FaviconFactory(get()))
                        .add(UrlKeyer())
                }.memoryCache { get<MemoryCache>() }
                .build()
        }
        single<ImageLoader>(ImageLoaderQualifiers.GENERATE_IMAGE) {
            ImageLoader
                .Builder(get<PlatformContext>())
                .components {
                    add(GenerateImageFactory(get()))
                        .add(GenerateImageKeyer())
                }.memoryCache { get<MemoryCache>() }
                .build()
        }
        single<ImageLoader>(ImageLoaderQualifiers.USER_IMAGE) {
            ImageLoader
                .Builder(get<PlatformContext>())
                .components {
                    add(UserImageFactory(get()))
                        .add(ImageKeyer())
                }.memoryCache { get<MemoryCache>() }
                .build()
        }
        single<MemoryCache> {
            MemoryCache
                .Builder()
                .strongReferencesEnabled(true)
                .weakReferencesEnabled(true)
                .maxSizeBytes(256L * 1024L * 1024L)
                .maxSizePercent(get<PlatformContext>(), 0.85)
                .build()
        }
        single<ThumbnailLoader> { DesktopThumbnailLoader(get(), get()) }
        single<VideoThumbnailLoader> { DesktopVideoThumbnailLoader(get(), get()) }
        // endregion

        // region Module loader
        single<ModuleDownloadManager> { ModuleDownloadManager(get(), get()) }
        single<ModuleManager> {
            val ocrModule = get<com.destroyedteam.nemessixpaste.image.OCRModule>()
            ModuleManager(
                mapOf(
                    ocrModule.moduleId to ocrModule,
                ),
            )
        }
        // endregion

        // region Path
        single<AppPathProvider> { appPathProvider }
        single<DesktopMigration> { DesktopMigration(get(), get(), get(), get()) }
        single<UserDataPathProvider> { UserDataPathProvider(get(), getPlatformPathProvider(get())) }
        // endregion

        // region Infra & misc
        single<AppShareService> { DesktopAppShareService(get(), get(), get(), get()) }
        single<CacheManager> { DesktopCacheManager(get(), get()) }
        single<NemessixPasteLogger> { nemessixPasteLogger }
        single<DeviceUtils> { deviceUtils }
        single<FilePersist> { FilePersist }
        single<FontManager> { DesktopFontManager(get()) }
        single<KLogger> { klogger }
        single<LocaleUtils> { DesktopLocaleUtils }
        single<Platform> { platform }
        single<QRCodeGenerator> { DesktopQRCodeGenerator(get(), get(), get()) }
        single<SyncInfoFactory> { SyncInfoFactory(get(), get()) }
        // endregion
    }
