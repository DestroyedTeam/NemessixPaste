package com.destroyedteam.nemessixpaste

import com.destroyedteam.nemessixpaste.app.DesktopAppWindowManager
import com.destroyedteam.nemessixpaste.app.MacAppWindowManager
import com.destroyedteam.nemessixpaste.clean.CleanScheduler
import com.destroyedteam.nemessixpaste.headless.HeadlessPasteboardService
import com.destroyedteam.nemessixpaste.image.GenerateImageService
import com.destroyedteam.nemessixpaste.image.ImageHandler
import com.destroyedteam.nemessixpaste.paste.CurrentPaste
import com.destroyedteam.nemessixpaste.paste.DefaultPasteSyncProcessManager
import com.destroyedteam.nemessixpaste.paste.DesktopCurrentPaste
import com.destroyedteam.nemessixpaste.paste.DesktopGuidePasteDataService
import com.destroyedteam.nemessixpaste.paste.DesktopPasteExportParamFactory
import com.destroyedteam.nemessixpaste.paste.DesktopPasteImportParamFactory
import com.destroyedteam.nemessixpaste.paste.DesktopPasteMenuService
import com.destroyedteam.nemessixpaste.paste.DesktopPasteTagMenuService
import com.destroyedteam.nemessixpaste.paste.DesktopSearchContentService
import com.destroyedteam.nemessixpaste.paste.DesktopSourceExclusionService
import com.destroyedteam.nemessixpaste.paste.DesktopTransferableConsumer
import com.destroyedteam.nemessixpaste.paste.DesktopTransferableProducer
import com.destroyedteam.nemessixpaste.paste.GuidePasteDataService
import com.destroyedteam.nemessixpaste.paste.MacShelfPasteDecisionController
import com.destroyedteam.nemessixpaste.paste.MacShelfReceiverCapabilityProvider
import com.destroyedteam.nemessixpaste.paste.PasteContentEditor
import com.destroyedteam.nemessixpaste.paste.PasteDataHelper
import com.destroyedteam.nemessixpaste.paste.PasteExportParamFactory
import com.destroyedteam.nemessixpaste.paste.PasteExportService
import com.destroyedteam.nemessixpaste.paste.PasteImportParamFactory
import com.destroyedteam.nemessixpaste.paste.PasteImportService
import com.destroyedteam.nemessixpaste.paste.PasteReleaseService
import com.destroyedteam.nemessixpaste.paste.PasteSyncProcessManager
import com.destroyedteam.nemessixpaste.paste.PasteboardService
import com.destroyedteam.nemessixpaste.paste.SearchContentService
import com.destroyedteam.nemessixpaste.paste.TransferableConsumer
import com.destroyedteam.nemessixpaste.paste.TransferableProducer
import com.destroyedteam.nemessixpaste.paste.UnknownMacShelfReceiverCapabilities
import com.destroyedteam.nemessixpaste.paste.composite.CompositeClipboardService
import com.destroyedteam.nemessixpaste.paste.composite.CompositeCollectorService
import com.destroyedteam.nemessixpaste.paste.createMacShelfPasteDecisionController
import com.destroyedteam.nemessixpaste.paste.extract.SubItemExtractorService
import com.destroyedteam.nemessixpaste.paste.getDesktopPasteboardService
import com.destroyedteam.nemessixpaste.paste.item.DefaultPasteItemReader
import com.destroyedteam.nemessixpaste.paste.item.PasteItemReader
import com.destroyedteam.nemessixpaste.paste.item.UpdatePasteItemHelper
import com.destroyedteam.nemessixpaste.paste.plugin.process.DiscardOversizedNonFilePlugin
import com.destroyedteam.nemessixpaste.paste.plugin.process.DistinctPlugin
import com.destroyedteam.nemessixpaste.paste.plugin.process.FileToUrlPlugin
import com.destroyedteam.nemessixpaste.paste.plugin.process.FilesToImagesPlugin
import com.destroyedteam.nemessixpaste.paste.plugin.process.GenerateTextPlugin
import com.destroyedteam.nemessixpaste.paste.plugin.process.GenerateUrlPlugin
import com.destroyedteam.nemessixpaste.paste.plugin.process.RemoveFolderImagePlugin
import com.destroyedteam.nemessixpaste.paste.plugin.process.RemoveHtmlImagePlugin
import com.destroyedteam.nemessixpaste.paste.plugin.process.RemoveInvalidPlugin
import com.destroyedteam.nemessixpaste.paste.plugin.process.SortPlugin
import com.destroyedteam.nemessixpaste.paste.plugin.process.TextToColorPlugin
import com.destroyedteam.nemessixpaste.paste.plugin.type.ColorTypePlugin
import com.destroyedteam.nemessixpaste.paste.plugin.type.FilesTypePlugin
import com.destroyedteam.nemessixpaste.paste.plugin.type.HtmlTypePlugin
import com.destroyedteam.nemessixpaste.paste.plugin.type.ImageTypePlugin
import com.destroyedteam.nemessixpaste.paste.plugin.type.RtfTypePlugin
import com.destroyedteam.nemessixpaste.paste.plugin.type.TextTypePlugin
import com.destroyedteam.nemessixpaste.paste.plugin.type.UrlTypePlugin
import com.destroyedteam.nemessixpaste.platform.Platform
import com.destroyedteam.nemessixpaste.rendering.OpenGraphService
import com.destroyedteam.nemessixpaste.rendering.RenderingService
import com.destroyedteam.nemessixpaste.sync.FilePullService
import com.destroyedteam.nemessixpaste.sync.PastePullCursorManager
import com.destroyedteam.nemessixpaste.sync.PastePullService
import com.destroyedteam.nemessixpaste.task.CleanPasteTaskExecutor
import com.destroyedteam.nemessixpaste.task.CleanTaskTaskExecutor
import com.destroyedteam.nemessixpaste.task.DelayedDeletePasteTaskExecutor
import com.destroyedteam.nemessixpaste.task.DeletePasteTaskExecutor
import com.destroyedteam.nemessixpaste.task.DesktopTaskSubmitter
import com.destroyedteam.nemessixpaste.task.OpenGraphTaskExecutor
import com.destroyedteam.nemessixpaste.task.PullFileTaskExecutor
import com.destroyedteam.nemessixpaste.task.PullIconTaskExecutor
import com.destroyedteam.nemessixpaste.task.SwitchLanguageTaskExecutor
import com.destroyedteam.nemessixpaste.task.SyncPasteTaskExecutor
import com.destroyedteam.nemessixpaste.task.TaskExecutor
import com.destroyedteam.nemessixpaste.task.TaskSubmitter
import com.destroyedteam.nemessixpaste.ui.model.PasteSearchViewModel
import com.destroyedteam.nemessixpaste.ui.model.PasteSelectionViewModel
import com.destroyedteam.nemessixpaste.ui.paste.inspector.InspectorAnalysisCache
import okio.Path
import org.koin.core.module.Module
import org.koin.core.qualifier.named
import org.koin.dsl.module
import java.awt.image.BufferedImage

fun desktopPasteComponentModule(headless: Boolean): Module =
    module {
        // region Pasteboard & transfer
        single<CurrentPaste> { DesktopCurrentPaste(lazy { get() }) }
        single<DesktopSourceExclusionService> { DesktopSourceExclusionService(get()) }
        single<PasteboardService> {
            if (headless) {
                HeadlessPasteboardService(get(), get())
            } else {
                getDesktopPasteboardService(
                    get(),
                    get(),
                    get(),
                    get(),
                    get(),
                    get(),
                    get(),
                    get(),
                    get(),
                    get(),
                    get(),
                    get(),
                )
            }
        }
        single<TransferableConsumer> {
            DesktopTransferableConsumer(
                get(),
                get(),
                get(),
                listOf(
                    get<ColorTypePlugin>(),
                    get<FilesTypePlugin>(),
                    get<HtmlTypePlugin>(),
                    get<RtfTypePlugin>(),
                    get<ImageTypePlugin>(),
                    get<TextTypePlugin>(),
                    get<UrlTypePlugin>(),
                ),
            )
        }
        single<TransferableProducer> {
            DesktopTransferableProducer(
                listOf(
                    get<FilesTypePlugin>(),
                    get<HtmlTypePlugin>(),
                    get<RtfTypePlugin>(),
                    get<ImageTypePlugin>(),
                    get<TextTypePlugin>(),
                    get<UrlTypePlugin>(),
                ),
            )
        }
        // endregion

        // Mac-only lazy binding. UNKNOWN is the honest production default, not a guessed receiver.
        single<MacShelfReceiverCapabilityProvider> { UnknownMacShelfReceiverCapabilities }
        single<MacShelfPasteDecisionController> {
            createMacShelfPasteDecisionController(
                manager = get<DesktopAppWindowManager>() as MacAppWindowManager,
                pasteboard = get(),
                search = get(),
                selection = { get<PasteSelectionViewModel>().currentSelectionIndexes() },
                receiverProvider = get(),
            )
        }

        // region Paste menu
        single<SubItemExtractorService> {
            SubItemExtractorService(get())
        }
        single<InspectorAnalysisCache> {
            InspectorAnalysisCache(subItemExtractor = get())
        }
        single<CompositeClipboardService> {
            CompositeClipboardService(get(), get())
        }
        single<CompositeCollectorService> {
            CompositeCollectorService(get())
        }
        single<DesktopPasteMenuService> {
            DesktopPasteMenuService(
                get(),
                get(),
                get(),
                get(),
                get(),
                get(),
                get(),
                get(),
                get(),
                get(),
                get(),
                get(),
                get(),
                get(),
                macPasteDecisionController = if (!headless && get<Platform>().isMacos()) get() else null,
                appFileChooser = get(),
                subItemExtractorService = get(),
                compositeClipboardService = get(),
                compositeCollectorService = get(),
                selectedPasteDataProvider = {
                    val vm = get<PasteSelectionViewModel>()
                    val results = get<PasteSearchViewModel>().searchResults.value
                    vm.currentSelectionIndexes().mapNotNull(results::getOrNull)
                },
            )
        }
        single<DesktopPasteTagMenuService> {
            DesktopPasteTagMenuService(get(), get())
        }
        // endregion

        // region Import & Export
        single<PasteExportParamFactory<Path>> { DesktopPasteExportParamFactory() }
        single<PasteExportService> { PasteExportService(get(), get(), get()) }
        single<PasteImportParamFactory<Path>> { DesktopPasteImportParamFactory() }
        single<PasteImportService> { PasteImportService(get(), get(), get(), get(), get()) }
        // endregion

        // region Paste data & items
        single<GuidePasteDataService> { DesktopGuidePasteDataService(get(), get(), get(), get(), get(), get()) }
        single<PasteDataHelper> { PasteDataHelper(get()) }
        single<PasteItemReader> { DefaultPasteItemReader() }
        single<PasteReleaseService> {
            PasteReleaseService(
                commonConfigManager = get(),
                currentPaste = get(),
                database = get(),
                notificationManager = get(),
                pasteDao = get(),
                pasteItemReader = get(),
                pastePullCursorManager = get(),
                // Plugin order is load-bearing (mobile assembles the same commonMain
                // plugins and must keep these invariants):
                // 1. RemoveInvalid must run first.
                // 2. DiscardOversizedNonFile must precede Distinct: FirstPlugin keeps only
                //    the first item per type and clears the rest from disk, so an oversized
                //    first item would otherwise destroy a smaller surviving variant before
                //    being discarded itself.
                // 3. Generate plugins run after Distinct and chain html/rtf -> text -> url/color.
                //    Any plugin placed after DiscardOversizedNonFile must never emit an item
                //    larger than its already-size-checked source, or it bypasses the limit.
                // 4. FilesToImages/FileToUrl rely on Distinct having merged multi-file items;
                //    Remove*Image must run after every plugin that can add image items.
                // 5. Sort must be last: the first item determines the row's type/hash/search content.
                pasteProcessPlugins =
                    listOf(
                        RemoveInvalidPlugin,
                        DiscardOversizedNonFilePlugin(get(), get()),
                        DistinctPlugin(get()),
                        GenerateTextPlugin(get()),
                        GenerateUrlPlugin,
                        TextToColorPlugin,
                        FilesToImagesPlugin(get()),
                        FileToUrlPlugin(get()),
                        RemoveFolderImagePlugin(get()),
                        RemoveHtmlImagePlugin(get()),
                        SortPlugin,
                    ),
                searchContentService = get(),
                syncRuntimeInfoDao = get(),
                taskSubmitter = get(),
                userDataPathProvider = get(),
                causalEchoGuard = getOrNull(),
            )
        }
        single<PasteSyncProcessManager<Long>> { DefaultPasteSyncProcessManager() }
        single<SearchContentService> { DesktopSearchContentService() }
        single<PasteContentEditor> { PasteContentEditor(get(), get(), get()) }
        single<UpdatePasteItemHelper> {
            UpdatePasteItemHelper(get(), get(), get())
        }
        // endregion

        // region Sync pull
        single<FilePullService> { FilePullService(get(), get(), get(), get(), get(), get()) }
        single<PastePullCursorManager> { PastePullCursorManager(get(), get()) }
        single<PastePullService> { PastePullService(get(), get(), get(), get()) }
        // endregion

        // region Tasks
        single<TaskExecutor> {
            TaskExecutor(
                listOf(
                    CleanPasteTaskExecutor(get(), get()),
                    CleanTaskTaskExecutor(get()),
                    DelayedDeletePasteTaskExecutor(get()),
                    DeletePasteTaskExecutor(get()),
                    OpenGraphTaskExecutor(
                        lazy { get<RenderingService<String>>(named("urlRendering")) },
                        get(),
                    ),
                    PullFileTaskExecutor(get(), get(), get(), get(), get(), get(), syncV4PastePipeline = getOrNull()),
                    PullIconTaskExecutor(get(), get(), get(), get(), syncV4PastePipeline = getOrNull()),
                    SwitchLanguageTaskExecutor(get(), get()),
                    SyncPasteTaskExecutor(
                        get(),
                        get(),
                        get(),
                        get(),
                        get(),
                        get(),
                        get(),
                        get(),
                        syncV4PastePipeline = getOrNull(),
                    ),
                ),
                get(),
            )
        }
        single<TaskSubmitter> { DesktopTaskSubmitter(get(), get(), get(), lazy { get() }) }
        // endregion

        // region Misc
        single<CleanScheduler> { CleanScheduler(get(), get(), get()) }
        single<GenerateImageService> { GenerateImageService() }
        single<RenderingService<String>>(named("urlRendering")) {
            OpenGraphService(get(), get(), get<ImageHandler<BufferedImage>>(), get(), get(), get(), get())
        }
        // endregion
    }
