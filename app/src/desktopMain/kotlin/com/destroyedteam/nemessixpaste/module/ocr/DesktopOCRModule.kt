package com.destroyedteam.nemessixpaste.module.ocr

import com.destroyedteam.nemessixpaste.app.AppFileType
import com.destroyedteam.nemessixpaste.app.DesktopAppWindowManager
import com.destroyedteam.nemessixpaste.app.WindowTrigger
import com.destroyedteam.nemessixpaste.config.DesktopConfigManager
import com.destroyedteam.nemessixpaste.i18n.GlobalCopywriter
import com.destroyedteam.nemessixpaste.i18n.SupportedLanguages.DE
import com.destroyedteam.nemessixpaste.i18n.SupportedLanguages.EN
import com.destroyedteam.nemessixpaste.i18n.SupportedLanguages.ES
import com.destroyedteam.nemessixpaste.i18n.SupportedLanguages.FA
import com.destroyedteam.nemessixpaste.i18n.SupportedLanguages.FR
import com.destroyedteam.nemessixpaste.i18n.SupportedLanguages.JA
import com.destroyedteam.nemessixpaste.i18n.SupportedLanguages.KO
import com.destroyedteam.nemessixpaste.i18n.SupportedLanguages.PT
import com.destroyedteam.nemessixpaste.i18n.SupportedLanguages.ZH
import com.destroyedteam.nemessixpaste.i18n.SupportedLanguages.ZH_HANT
import com.destroyedteam.nemessixpaste.image.OCRModule
import com.destroyedteam.nemessixpaste.module.DownloadState
import com.destroyedteam.nemessixpaste.module.DownloadTask
import com.destroyedteam.nemessixpaste.module.ModuleDownloadState
import com.destroyedteam.nemessixpaste.path.AppPathProvider
import com.destroyedteam.nemessixpaste.platform.macos.api.MacosApi
import com.destroyedteam.nemessixpaste.platform.windows.WindowsWinRtOcrHelper
import com.destroyedteam.nemessixpaste.ui.NavigationManager
import com.destroyedteam.nemessixpaste.ui.OCR
import com.destroyedteam.nemessixpaste.ui.management.openManagement
import com.destroyedteam.nemessixpaste.utils.getFileUtils
import com.destroyedteam.nemessixpaste.utils.getPlatformUtils
import com.destroyedteam.nemessixpaste.utils.ioDispatcher
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okio.Path
import org.bytedeco.javacpp.BytePointer
import org.bytedeco.leptonica.global.leptonica
import org.bytedeco.tesseract.TessBaseAPI
import org.bytedeco.tesseract.global.tesseract
import kotlin.coroutines.cancellation.CancellationException

class DesktopOCRModule(
    private val appPathProvider: AppPathProvider,
    private val appWindowManager: DesktopAppWindowManager,
    private val configManager: DesktopConfigManager,
    private val copywriter: GlobalCopywriter,
    private val navigateManager: NavigationManager,
    private val apiFactory: ((String) -> TessBaseAPI?)? = null,
    private val windowsWinRtOcrHelper: WindowsWinRtOcrHelper = WindowsWinRtOcrHelper(),
) : OCRModule {

    companion object Companion {
        const val MODULE_ID = "OCR"

        val fileUtils = getFileUtils()

        fun getTrainedDataName(language: String): String? =
            when (language) {
                DE -> "deu"
                EN -> "eng"
                ES -> "spa"
                FA -> "fas"
                FR -> "fra"
                PT -> "por"
                KO -> "kor"
                JA -> "jpn"
                ZH -> "chi_sim"
                ZH_HANT -> "chi_tra"
                else -> null
            }

        fun getLanguageName(trainedDataName: String): String? =
            when (trainedDataName) {
                "deu" -> DE
                "eng" -> EN
                "spa" -> ES
                "fas" -> FA
                "fra" -> FR
                "por" -> PT
                "kor" -> KO
                "jpn" -> JA
                "chi_sim" -> ZH
                "chi_tra" -> ZH_HANT
                else -> null
            }

        fun splitOcrLanguages(languages: String): List<String> =
            languages
                .split("+")
                .map {
                    it.trim()
                }.filter { it.isNotEmpty() }
    }

    private val logger = KotlinLogging.logger {}

    override val moduleId: String = MODULE_ID

    override val desc: String = "Optical Character Recognition Module"

    private val mutex = Mutex()

    private val trainedDataPath =
        run {
            val modulePath =
                appPathProvider.resolve(
                    appFileType = AppFileType.MODULE,
                )

            val path = modulePath.resolve(moduleId)
            appPathProvider.autoCreateDir(path)
            path
        }

    private var currentOrcLanguages: String? = null

    private var api: TessBaseAPI? = null

    private val cachedWinRtReadiness by lazy {
        windowsWinRtOcrHelper.queryReadiness()
    }

    internal fun selectPreferredWinRtLanguage(appLanguage: String): String? {
        val readiness = cachedWinRtReadiness
        if (!readiness.available || readiness.installedLanguages.isEmpty()) return null
        val preferredCandidates =
            when (appLanguage.lowercase()) {
                "zh", "zh_cn", "zh-cn" -> listOf("zh-Hans-CN", "en-US")
                "zh_hant", "zh-tw", "zh_tw" -> listOf("zh-Hant-TW", "zh-Hans-CN", "en-US")
                "ja" -> listOf("ja-JP", "en-US")
                "ko" -> listOf("ko-KR", "en-US")
                else -> listOf("en-US", "zh-Hans-CN")
            }
        for (candidate in preferredCandidates) {
            val matched =
                readiness.installedLanguages.firstOrNull {
                    WindowsWinRtOcrHelper.matchesBcp47Language(it.languageTag, candidate)
                }
            if (matched != null) return matched.languageTag
        }
        return readiness.installedLanguages.first().languageTag
    }

    private fun createApi(ocrLanguage: String): TessBaseAPI? {
        val innerApi = TessBaseAPI()
        val dataPath = BytePointer(trainedDataPath.toString())
        val language = BytePointer(ocrLanguage)
        return try {
            if (innerApi.Init(dataPath, language) != 0) {
                innerApi.deallocate()
                null
            } else {
                innerApi.SetPageSegMode(6)
                innerApi
            }
        } finally {
            dataPath.deallocate()
            language.deallocate()
        }
    }

    private fun existLanguages(languages: List<String>): List<String> =
        languages.filter { language ->
            val trainedDataFile = trainedDataPath.resolve("$language.traineddata")
            fileUtils.existFile(trainedDataFile)
        }

    private fun getDownloadUrl(trainedDataName: String): String =
        "https://raw.githubusercontent.com/tesseract-ocr/tessdata/main/${getFileName(trainedDataName)}"

    private fun getFileName(trainedDataName: String): String = "$trainedDataName.traineddata"

    private fun updateOrCreateApi(newOcrLanguages: String) {
        if (newOcrLanguages.isEmpty()) {
            configManager.updateConfig("ocrLanguage", newOcrLanguages)
            currentOrcLanguages = null
            api?.End()
            api?.deallocate()
            api = null
        } else if (currentOrcLanguages != newOcrLanguages || api == null) {
            // Build the replacement before changing either persisted language selection
            // or the working recognizer. Failed Init must remain retryable and must not
            // turn an unusable language into a successful-looking Loaded row.
            val replacement =
                checkNotNull((apiFactory ?: ::createApi)(newOcrLanguages)) {
                    "Failed to initialize OCR language model"
                }
            val previous = api
            api = replacement
            currentOrcLanguages = newOcrLanguages
            configManager.updateConfig("ocrLanguage", newOcrLanguages)
            previous?.End()
            previous?.deallocate()
        }
    }

    override suspend fun addLanguage(language: String): Unit =
        withContext(ioDispatcher) {
            mutex.withLock {
                getTrainedDataName(language)?.let {
                    val ocrLanguage = configManager.getCurrentConfig().ocrLanguage
                    val languageSet = splitOcrLanguages(ocrLanguage).toSet()

                    val newLanguageSet = languageSet + it
                    val newOcrLanguages = newLanguageSet.joinToString("+")
                    updateOrCreateApi(newOcrLanguages)
                }
            }
        }

    override suspend fun removeLanguage(language: String): Unit =
        withContext(ioDispatcher) {
            mutex.withLock {
                val ocrLanguageList = splitOcrLanguages(configManager.getCurrentConfig().ocrLanguage)

                val newOcrLanguages =
                    ocrLanguageList
                        .filter { getTrainedDataName(language) != it }
                        .joinToString("+")
                updateOrCreateApi(newOcrLanguages)
            }
        }

    suspend fun setLanguages(trainedDataNames: List<String>): Unit =
        withContext(ioDispatcher) {
            mutex.withLock {
                updateOrCreateApi(trainedDataNames.joinToString("+"))
            }
        }

    override suspend fun extractText(path: Path): Result<String> =
        withContext(ioDispatcher) {
            try {
                // On macOS production runs (no injected test TessBaseAPI factory), prefer zero-bundle
                // native Apple Vision OCR (VNRecognizeTextRequest) which requires no downloaded traineddata
                // and delivers higher accuracy on Chinese/English mixed screenshots.
                if (apiFactory == null && getPlatformUtils().platform.isMacos()) {
                    val visionResult =
                        runCatching {
                            MacosApi.getString(MacosApi.INSTANCE.recognizeTextInImage(path.toString()))
                        }.getOrNull()
                    if (visionResult != null) {
                        return@withContext Result.success(visionResult)
                    }
                }
                if (apiFactory == null && getPlatformUtils().platform.isWindows()) {
                    val preferredLang = selectPreferredWinRtLanguage(configManager.getCurrentConfig().language)
                    if (preferredLang != null) {
                        val winRtText =
                            windowsWinRtOcrHelper
                                .recognizeImage(path.toFile(), languageTag = preferredLang)
                                .getOrNull()
                        if (!winRtText.isNullOrBlank()) {
                            return@withContext Result.success(winRtText)
                        }
                    } else if (cachedWinRtReadiness.missingCapabilityHints.isNotEmpty()) {
                        logger.info {
                            "Windows WinRT OCR missing optional language packs: " +
                                cachedWinRtReadiness.missingCapabilityHints
                        }
                    }
                }
                mutex.withLock {
                    val ocrLanguage = configManager.getCurrentConfig().ocrLanguage
                    val ocrLanguageList = splitOcrLanguages(ocrLanguage)
                    if (ocrLanguageList.isEmpty()) {
                        navigateManager.openManagement(OCR, appWindowManager, WindowTrigger.SYSTEM)
                        return@withLock Result.failure(IllegalStateException("OCR languages are not ready"))
                    } else {
                        val existLanguages = existLanguages(ocrLanguageList)
                        if (existLanguages.isEmpty()) {
                            updateOrCreateApi("")
                            navigateManager.openManagement(OCR, appWindowManager, WindowTrigger.SYSTEM)
                            return@withLock Result.failure(IllegalStateException("OCR languages are not ready"))
                        } else if (existLanguages.size != ocrLanguageList.size || api == null) {
                            val newOcrLanguages = existLanguages.joinToString("+")
                            updateOrCreateApi(newOcrLanguages)
                        }

                        api?.let {
                            extractTextFromImage(it, path)
                        } ?: run {
                            Result.failure(IllegalStateException("Failed to initialize Tesseract API"))
                        }
                    }
                }
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                logger.error(error) { "Failed to initialize OCR for extraction" }
                Result.failure(error)
            }
        }

    private fun extractTextFromImage(
        api: TessBaseAPI,
        path: Path,
    ): Result<String> =
        runCatching {
            val image = leptonica.pixRead(path.toString())
            try {
                api.SetImage(image)

                api.Recognize(null)

                val text =
                    buildString {
                        val iterator = api.GetIterator()
                        val level = tesseract.RIL_SYMBOL

                        if (iterator != null) {
                            var previousChar: String? = null
                            var isNewWord: Boolean

                            do {
                                isNewWord = iterator.IsAtBeginningOf(tesseract.RIL_WORD)

                                val charPointer = iterator.GetUTF8Text(level)
                                val currentChar = charPointer?.string

                                if (currentChar != null && currentChar.isNotEmpty()) {
                                    if (isNewWord && previousChar != null && isNotEmpty()) {
                                        if (shouldAddSpace(previousChar, currentChar)) {
                                            append(" ")
                                        }
                                    }

                                    append(currentChar)
                                    previousChar = currentChar
                                }
                            } while (iterator.Next(level))

                            iterator.deallocate()
                        }
                    }
                text
            } finally {
                api.Clear()
                leptonica.pixDestroy(image)
            }
        }.onFailure { e ->
            logger.error(e) { "Failed to extract text from $path" }
        }

    private fun shouldAddSpace(
        lastText: String,
        currentText: String,
    ): Boolean {
        if (lastText.isEmpty() || currentText.isEmpty()) return false

        val lastChar = lastText.last()
        val currentChar = currentText.first()

        val isCJK = { c: Char ->
            c in '\u4e00'..'\u9fa5' ||
                c in '\u3040'..'\u309f' ||
                c in '\u30a0'..'\u30ff' ||
                c in '\uac00'..'\ud7af'
        }

        val isChinesePunctuation = { c: Char ->
            c in "，。！？、：；（）【】《》"
        }

        return !(
            isCJK(lastChar) ||
                isCJK(currentChar) ||
                isChinesePunctuation(lastChar) ||
                isChinesePunctuation(currentChar)
        )
    }

    override fun getCurrentFilePathList(): List<Path> =
        appPathProvider
            .resolve(moduleId, AppFileType.MODULE)
            .let { modulePath ->
                fileUtils.listFiles(modulePath)
            }

    override fun getFilePath(taskId: String): Path? =
        getTrainedDataName(taskId)?.let { trainedDataName ->
            appPathProvider
                .resolve(moduleId, AppFileType.MODULE)
                .resolve("$trainedDataName.traineddata")
        }

    override fun getModuleInitDownloadState(): ModuleDownloadState {
        val languages = copywriter.getAllLanguages()
        val ocrPath =
            appPathProvider
                .resolve(moduleId, AppFileType.MODULE)
        val allTrainedDataPathList =
            languages
                .mapNotNull { language -> getTrainedDataName(language.abridge) }
                .map { name -> ocrPath.resolve("$name.traineddata") }

        val existTrainedDataPathList = getCurrentFilePathList()

        val fileStates =
            buildMap {
                allTrainedDataPathList.forEach { path ->
                    getLanguageName(path.name.removeSuffix(".traineddata"))?.let { languageName ->
                        put(
                            languageName,
                            if (path in existTrainedDataPathList) {
                                DownloadState.Completed(languageName, path)
                            } else {
                                DownloadState.Idle(languageName)
                            },
                        )
                    }
                }
            }

        return ModuleDownloadState(
            moduleId = moduleId,
            totalFiles = allTrainedDataPathList.size,
            completedFiles = existTrainedDataPathList.size,
            fileStates = fileStates,
        )
    }

    override fun createDownloadTask(id: String): DownloadTask? =
        getTrainedDataName(id)?.let { trainedDataName ->
            val url = getDownloadUrl(trainedDataName)
            val fileName = getFileName(trainedDataName)
            DownloadTask(
                id = id,
                url = url,
                fileName = fileName,
                savePath = appPathProvider.resolve(moduleId, AppFileType.MODULE),
                moduleId = moduleId,
            )
        }
}
