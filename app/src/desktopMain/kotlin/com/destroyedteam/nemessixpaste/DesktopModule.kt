package com.destroyedteam.nemessixpaste

import com.destroyedteam.nemessixpaste.app.AppEnv
import com.destroyedteam.nemessixpaste.config.AppMetadataRepository
import com.destroyedteam.nemessixpaste.config.DesktopConfigManager
import com.destroyedteam.nemessixpaste.config.DevConfig
import com.destroyedteam.nemessixpaste.core.nativecore.NemessixCoreBridge
import com.destroyedteam.nemessixpaste.db.DesktopDriverFactory
import com.destroyedteam.nemessixpaste.db.DriverFactory
import com.destroyedteam.nemessixpaste.db.createDatabase
import com.destroyedteam.nemessixpaste.db.paste.PasteDao
import com.destroyedteam.nemessixpaste.db.paste.PasteTagDao
import com.destroyedteam.nemessixpaste.db.paste.QueryPasteTag
import com.destroyedteam.nemessixpaste.db.paste.SearchPasteData
import com.destroyedteam.nemessixpaste.db.paste.SqlPasteDao
import com.destroyedteam.nemessixpaste.db.paste.SqlPasteTagDao
import com.destroyedteam.nemessixpaste.db.secure.SecureIO
import com.destroyedteam.nemessixpaste.db.secure.SqlSecureDao
import com.destroyedteam.nemessixpaste.db.sync.SqlSyncRuntimeInfoDao
import com.destroyedteam.nemessixpaste.db.sync.SyncRuntimeInfoDao
import com.destroyedteam.nemessixpaste.db.syncgroup.SqlSyncGroupDao
import com.destroyedteam.nemessixpaste.db.syncgroup.SyncGroupDao
import com.destroyedteam.nemessixpaste.db.task.SqlTaskDao
import com.destroyedteam.nemessixpaste.db.task.TaskDao
import com.destroyedteam.nemessixpaste.headless.headlessUiModule
import com.destroyedteam.nemessixpaste.headless.headlessViewModelModule
import com.destroyedteam.nemessixpaste.image.OCRModule
import com.destroyedteam.nemessixpaste.log.NemessixPasteLogger
import com.destroyedteam.nemessixpaste.module.ocr.DesktopOCRModule
import com.destroyedteam.nemessixpaste.net.plugin.ClientDecryptPlugin
import com.destroyedteam.nemessixpaste.net.plugin.ClientEncryptPlugin
import com.destroyedteam.nemessixpaste.net.plugin.ServerDecryptionPluginFactory
import com.destroyedteam.nemessixpaste.net.plugin.ServerEncryptPluginFactory
import com.destroyedteam.nemessixpaste.paste.plugin.type.ColorTypePlugin
import com.destroyedteam.nemessixpaste.paste.plugin.type.DesktopColorTypePlugin
import com.destroyedteam.nemessixpaste.paste.plugin.type.DesktopFilesTypePlugin
import com.destroyedteam.nemessixpaste.paste.plugin.type.DesktopHtmlTypePlugin
import com.destroyedteam.nemessixpaste.paste.plugin.type.DesktopImageTypePlugin
import com.destroyedteam.nemessixpaste.paste.plugin.type.DesktopRtfTypePlugin
import com.destroyedteam.nemessixpaste.paste.plugin.type.DesktopTextTypePlugin
import com.destroyedteam.nemessixpaste.paste.plugin.type.DesktopUrlTypePlugin
import com.destroyedteam.nemessixpaste.paste.plugin.type.FilesTypePlugin
import com.destroyedteam.nemessixpaste.paste.plugin.type.HtmlTypePlugin
import com.destroyedteam.nemessixpaste.paste.plugin.type.ImageTypePlugin
import com.destroyedteam.nemessixpaste.paste.plugin.type.RtfTypePlugin
import com.destroyedteam.nemessixpaste.paste.plugin.type.TextTypePlugin
import com.destroyedteam.nemessixpaste.paste.plugin.type.UrlTypePlugin
import com.destroyedteam.nemessixpaste.path.AppPathProvider
import com.destroyedteam.nemessixpaste.platform.Platform
import com.destroyedteam.nemessixpaste.secure.DesktopSecureStoreFactory
import com.destroyedteam.nemessixpaste.secure.DesktopSyncSecretBox
import com.destroyedteam.nemessixpaste.secure.SecureKeyPairSerializer
import com.destroyedteam.nemessixpaste.secure.SecureStore
import com.destroyedteam.nemessixpaste.secure.SecureStoreFactory
import com.destroyedteam.nemessixpaste.secure.SyncSecretBox
import com.destroyedteam.nemessixpaste.ui.model.GeneralPasteSearchViewModel
import com.destroyedteam.nemessixpaste.ui.model.MarketingPasteData
import com.destroyedteam.nemessixpaste.ui.model.MarketingPasteSearchViewModel
import com.destroyedteam.nemessixpaste.ui.model.PasteSearchViewModel
import com.destroyedteam.nemessixpaste.ui.model.PasteSelectionViewModel
import com.destroyedteam.nemessixpaste.utils.DeviceUtils
import com.destroyedteam.nemessixpaste.utils.getAppEnvUtils
import io.github.oshai.kotlinlogging.KLogger
import org.koin.core.KoinApplication
import org.koin.core.context.GlobalContext
import org.koin.core.module.Module
import org.koin.dsl.bind
import org.koin.dsl.module

class DesktopModule(
    private val appEnv: AppEnv,
    private val appMetadataRepository: AppMetadataRepository,
    private val appPathProvider: AppPathProvider,
    private val configManager: DesktopConfigManager,
    private val nemessixPasteLogger: NemessixPasteLogger,
    private val deviceUtils: DeviceUtils,
    private val klogger: KLogger,
    private val platform: Platform,
    private val headless: Boolean = false,
) : NemessixPasteModule {

    val marketingMode = getAppEnvUtils().isDevelopment() && DevConfig.marketingMode

    private val pairingBackend =
        resolveDesktopPairingBackend(
            appEnv = appEnv,
            developmentV3InteropEnabled =
                appEnv == AppEnv.DEVELOPMENT && DevConfig.pairingV3InteropEnabled,
            libcryptoResolution = desktopLibcryptoResolution(appEnv, platform, appPathProvider),
        )

    override fun appModule() =
        desktopAppModule(
            appEnv,
            appMetadataRepository,
            appPathProvider,
            configManager,
            nemessixPasteLogger,
            deviceUtils,
            klogger,
            platform,
            pairingBackend,
        )

    override fun extensionModule() =
        module {
            single { DesktopOCRModule(get(), get(), get(), get(), get()) } bind OCRModule::class
        }

    // SqlDelight
    override fun sqlDelightModule() =
        module {
            single<Database> { createDatabase(get()) }
            single<DriverFactory> { DesktopDriverFactory(get()) }
            single<PasteDao> {
                SqlPasteDao(
                    appInfo = get(),
                    database = get(),
                    pasteItemReader = get(),
                    searchContentService = get(),
                    taskSubmitter = get(),
                    userDataPathProvider = get(),
                )
            }
            single<PasteTagDao> { SqlPasteTagDao(get()) }
            single<QueryPasteTag> { get<PasteTagDao>() }
            single<SearchPasteData> { get<PasteDao>() }
            single<SecureIO> { SqlSecureDao(get()) }
            single<SyncGroupDao> { SqlSyncGroupDao(get()) }
            single<SyncRuntimeInfoDao> { SqlSyncRuntimeInfoDao(get()) }
            single<TaskDao> { SqlTaskDao(get()) }
        }

    override fun networkModule() = desktopNetworkModule(marketingMode, headless)

    // SecurityModule
    override fun securityModule() =
        module {
            single<ClientDecryptPlugin> { ClientDecryptPlugin(get()) }
            single<ClientEncryptPlugin> { ClientEncryptPlugin(get()) }
            single<SecureKeyPairSerializer> { SecureKeyPairSerializer() }
            single<SecureStore> { get<SecureStoreFactory>().createSecureStore() }
            single<SecureStoreFactory> { DesktopSecureStoreFactory(get(), get(), get(), get(), get()) }
            single<ServerDecryptionPluginFactory> { ServerDecryptionPluginFactory(get()) }
            single<ServerEncryptPluginFactory> { ServerEncryptPluginFactory(get()) }
            single<SyncSecretBox> { DesktopSyncSecretBox(get(), get(), get()) }
        }

    // PasteTypePluginModule
    override fun pasteTypePluginModule() =
        module {
            single<ColorTypePlugin> { DesktopColorTypePlugin() }
            single<FilesTypePlugin> { DesktopFilesTypePlugin(get(), get(), get(), get()) }
            single<HtmlTypePlugin> { DesktopHtmlTypePlugin(get()) }
            single<ImageTypePlugin> { DesktopImageTypePlugin(get(), get(), get(), get()) }
            single<RtfTypePlugin> { DesktopRtfTypePlugin() }
            single<TextTypePlugin> { DesktopTextTypePlugin() }
            single<UrlTypePlugin> { DesktopUrlTypePlugin(get()) }
        }

    override fun pasteComponentModule() = desktopPasteComponentModule(headless)

    override fun uiModule() = desktopUiModule()

    // ViewModelModule
    override fun viewModelModule() =
        module {
            single<MarketingPasteData> { MarketingPasteData(get(), get()) }
            single<PasteSearchViewModel> {
                if (marketingMode) {
                    MarketingPasteSearchViewModel(get())
                } else {
                    GeneralPasteSearchViewModel(get(), get(), get())
                }
            }
            single<PasteSelectionViewModel> {
                PasteSelectionViewModel(
                    get(),
                    get(),
                    get(),
                    macPasteDecisionController =
                        if (!headless &&
                            platform.isMacos()
                        ) {
                            get()
                        } else {
                            null
                        },
                )
            }
        }

    fun modules(): List<Module> =
        if (headless) {
            listOf(
                appModule(),
                extensionModule(),
                sqlDelightModule(),
                networkModule(),
                securityModule(),
                pasteTypePluginModule(),
                pasteComponentModule(),
                headlessUiModule(),
                headlessViewModelModule(),
            )
        } else {
            listOf(
                appModule(),
                extensionModule(),
                sqlDelightModule(),
                networkModule(),
                securityModule(),
                pasteTypePluginModule(),
                pasteComponentModule(),
                uiModule(),
                viewModelModule(),
            )
        }

    fun initKoinApplication(): KoinApplication {
        NemessixCoreBridge.installSharedAccelerators()
        return GlobalContext.startKoin {
            modules(this@DesktopModule.modules())
        }
    }
}
