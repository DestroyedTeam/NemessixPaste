package com.destroyedteam.nemessixpaste.platform.windows

import io.github.oshai.kotlinlogging.KotlinLogging
import java.io.File
import java.util.Base64
import java.util.concurrent.TimeUnit

data class WinRtOcrLanguageInfo(
    val languageTag: String,
    val displayName: String,
)

data class WinRtOcrReadiness(
    val available: Boolean,
    val maxImageDimension: Int = 0,
    val installedLanguages: List<WinRtOcrLanguageInfo> = emptyList(),
    val missingLanguages: List<String> = emptyList(),
    val missingCapabilityHints: Map<String, String> = emptyMap(),
    val errorMessage: String? = null,
) {
    fun supportsLanguage(requestedTag: String): Boolean =
        installedLanguages.any { WindowsWinRtOcrHelper.matchesBcp47Language(it.languageTag, requestedTag) }
}

data class WinRtOcrCommandOutput(
    val exitCode: Int,
    val stdout: String,
    val stderr: String = "",
)

internal fun interface WinRtOcrCommandRunner {
    fun runPowerShellEncoded(
        encodedCommand: String,
        timeoutMs: Long,
    ): WinRtOcrCommandOutput
}

/**
 * Self-contained Windows 10/11 WinRT `Windows.Media.Ocr.OcrEngine` readiness & capability helper.
 *
 * Surfaces installed recognizer languages and missing Windows OCR Feature-on-Demand capabilities
 * (for example, `Language.OCR~~~zh-CN~0.0.1.0` when `zh-Hans-CN` is `NotPresent` on an `en-US`
 * Windows 11 installation) cleanly without throwing so callers can degrade or guide language-pack
 * installation gracefully.
 */
class WindowsWinRtOcrHelper internal constructor(
    private val isWindowsHost: () -> Boolean,
    private val commandRunner: WinRtOcrCommandRunner,
) {
    constructor() : this(
        isWindowsHost = { System.getProperty("os.name").orEmpty().contains("Windows", ignoreCase = true) },
        commandRunner = DefaultWinRtOcrCommandRunner,
    )

    companion object {
        private val logger = KotlinLogging.logger {}

        val DEFAULT_REQUIRED_LANGUAGES: List<String> = listOf("zh-Hans-CN", "en-US")

        private const val DEFAULT_TIMEOUT_MS = 10_000L

        internal fun capabilityNameForLanguage(languageTag: String): String? =
            when (normalizeTag(languageTag)) {
                "zh-hans-cn", "zh-cn", "zh-hans" -> "Language.OCR~~~zh-CN~0.0.1.0"
                "zh-hant-tw", "zh-tw" -> "Language.OCR~~~zh-TW~0.0.1.0"
                "zh-hant-hk", "zh-hk" -> "Language.OCR~~~zh-HK~0.0.1.0"
                "en-us" -> "Language.OCR~~~en-US~0.0.1.0"
                "en-gb" -> "Language.OCR~~~en-GB~0.0.1.0"
                "ja-jp", "ja" -> "Language.OCR~~~ja-JP~0.0.1.0"
                "ko-kr", "ko" -> "Language.OCR~~~ko-KR~0.0.1.0"
                else -> null
            }

        internal fun matchesBcp47Language(
            installedTag: String,
            requestedTag: String,
        ): Boolean {
            val installed = normalizeTag(installedTag)
            val requested = normalizeTag(requestedTag)
            if (installed == requested) return true
            if (isSimplifiedChineseTag(installed) && isSimplifiedChineseTag(requested)) return true
            if (isTraditionalChineseTwTag(installed) && isTraditionalChineseTwTag(requested)) return true
            if (isTraditionalChineseHkTag(installed) && isTraditionalChineseHkTag(requested)) return true
            val installedPrimary = installed.substringBefore('-')
            val requestedPrimary = requested.substringBefore('-')
            // Only match bare primary tags (e.g. "en" <-> "en-US", "ja" <-> "ja-JP"), never
            // conflating zh-Hans-CN with zh-Hant-TW.
            return installedPrimary != "zh" &&
                (installed == requestedPrimary || requested == installedPrimary)
        }

        private fun normalizeTag(tag: String): String = tag.trim().replace('_', '-').lowercase()

        private fun isSimplifiedChineseTag(normalized: String): Boolean =
            normalized in setOf("zh-hans-cn", "zh-cn", "zh-hans", "zh-sg", "zh-hans-sg")

        private fun isTraditionalChineseTwTag(normalized: String): Boolean =
            normalized in setOf("zh-hant-tw", "zh-tw", "zh-hant")

        private fun isTraditionalChineseHkTag(normalized: String): Boolean =
            normalized in setOf("zh-hant-hk", "zh-hk", "zh-mo", "zh-hant-mo")

        internal fun encodePowerShellScript(script: String): String =
            Base64.getEncoder().encodeToString(script.toByteArray(Charsets.UTF_16LE))

        internal fun buildReadinessProbeScript(): String =
            """
            ${'$'}ErrorActionPreference = 'Stop'
            [Console]::OutputEncoding = [System.Text.UTF8Encoding]::new(${'$'}false)
            Add-Type -AssemblyName System.Runtime.WindowsRuntime
            ${'$'}null = [Windows.Media.Ocr.OcrEngine, Windows.Foundation, ContentType=WindowsRuntime]
            ${'$'}langs = [Windows.Media.Ocr.OcrEngine]::AvailableRecognizerLanguages
            Write-Output ("MAX_DIM=" + [Windows.Media.Ocr.OcrEngine]::MaxImageDimension)
            foreach (${'$'}l in ${'$'}langs) {
                Write-Output ("LANG=" + ${'$'}l.LanguageTag + "`t" + ${'$'}l.DisplayName)
            }
            """.trimIndent()

        internal fun buildRecognizeImageScript(
            imagePath: String,
            languageTag: String,
        ): String {
            val escapedPath = imagePath.replace("'", "''")
            val escapedTag = languageTag.replace("'", "''")
            return """
                ${'$'}ErrorActionPreference = 'Stop'
                [Console]::OutputEncoding = [System.Text.UTF8Encoding]::new(${'$'}false)
                Add-Type -AssemblyName System.Runtime.WindowsRuntime
                ${'$'}asTaskGeneric = ([System.WindowsRuntimeSystemExtensions].GetMethods() | Where-Object { ${'$'}_.Name -eq 'AsTask' -and ${'$'}_.GetParameters().Count -eq 1 -and ${'$'}_.GetParameters()[0].ParameterType.Name -eq 'IAsyncOperation`1' })[0]
                function Await-WinRt(${'$'}op, [Type]${'$'}resultType) {
                    ${'$'}task = ${'$'}asTaskGeneric.MakeGenericMethod(${'$'}resultType).Invoke(${'$'}null, @(${'$'}op))
                    ${'$'}task.Wait()
                    return ${'$'}task.Result
                }
                ${'$'}null = [Windows.Storage.StorageFile, Windows.Foundation, ContentType=WindowsRuntime]
                ${'$'}null = [Windows.Graphics.Imaging.BitmapDecoder, Windows.Foundation, ContentType=WindowsRuntime]
                ${'$'}null = [Windows.Graphics.Imaging.SoftwareBitmap, Windows.Foundation, ContentType=WindowsRuntime]
                ${'$'}null = [Windows.Media.Ocr.OcrEngine, Windows.Foundation, ContentType=WindowsRuntime]
                ${'$'}null = [Windows.Media.Ocr.OcrResult, Windows.Foundation, ContentType=WindowsRuntime]
                ${'$'}null = [Windows.Globalization.Language, Windows.Foundation, ContentType=WindowsRuntime]
                ${'$'}lang = [Windows.Globalization.Language]::new('$escapedTag')
                if (-not [Windows.Media.Ocr.OcrEngine]::IsLanguageSupported(${'$'}lang)) {
                    throw "OCR_LANGUAGE_NOT_INSTALLED:$escapedTag"
                }
                ${'$'}engine = [Windows.Media.Ocr.OcrEngine]::TryCreateFromLanguage(${'$'}lang)
                if (${'$'}null -eq ${'$'}engine) {
                    throw "OCR_ENGINE_UNAVAILABLE:$escapedTag"
                }
                ${'$'}file = Await-WinRt ([Windows.Storage.StorageFile]::GetFileFromPathAsync('$escapedPath')) ([Windows.Storage.StorageFile])
                ${'$'}stream = Await-WinRt (${'$'}file.OpenAsync([Windows.Storage.FileAccessMode]::Read)) ([Windows.Storage.Streams.IRandomAccessStream])
                try {
                    ${'$'}decoder = Await-WinRt ([Windows.Graphics.Imaging.BitmapDecoder]::CreateAsync(${'$'}stream)) ([Windows.Graphics.Imaging.BitmapDecoder])
                    ${'$'}bitmap = Await-WinRt (${'$'}decoder.GetSoftwareBitmapAsync()) ([Windows.Graphics.Imaging.SoftwareBitmap])
                    try {
                        ${'$'}result = Await-WinRt (${'$'}engine.RecognizeAsync(${'$'}bitmap)) ([Windows.Media.Ocr.OcrResult])
                        ${'$'}lines = @(${'$'}result.Lines | ForEach-Object { ${'$'}_.Text })
                        Write-Output ([string]::Join("`n", ${'$'}lines))
                    } finally {
                        ${'$'}bitmap.Dispose()
                    }
                } finally {
                    ${'$'}stream.Dispose()
                }
                """.trimIndent()
        }

        internal fun parseReadinessOutput(
            stdout: String,
            requiredLanguages: List<String>,
        ): WinRtOcrReadiness {
            var maxDim = 0
            val installed = mutableListOf<WinRtOcrLanguageInfo>()
            for (rawLine in stdout.lineSequence()) {
                val line = rawLine.trimEnd('\r')
                when {
                    line.startsWith("MAX_DIM=") -> {
                        maxDim = line.removePrefix("MAX_DIM=").trim().toIntOrNull() ?: 0
                    }
                    line.startsWith("LANG=") -> {
                        val payload = line.removePrefix("LANG=")
                        val tabIdx = payload.indexOf('\t')
                        val tag = (if (tabIdx >= 0) payload.substring(0, tabIdx) else payload).trim()
                        val display = (if (tabIdx >= 0) payload.substring(tabIdx + 1) else tag).trim()
                        if (tag.isNotEmpty()) {
                            installed.add(WinRtOcrLanguageInfo(languageTag = tag, displayName = display))
                        }
                    }
                }
            }
            val missing =
                requiredLanguages.filter { req ->
                    installed.none { matchesBcp47Language(it.languageTag, req) }
                }
            val hints = LinkedHashMap<String, String>()
            for (tag in missing) {
                capabilityNameForLanguage(tag)?.let { cap ->
                    hints[tag] = cap
                }
            }
            return WinRtOcrReadiness(
                available = installed.isNotEmpty() || maxDim > 0,
                maxImageDimension = maxDim,
                installedLanguages = installed,
                missingLanguages = missing,
                missingCapabilityHints = hints,
            )
        }
    }

    /**
     * Queries installed WinRT `OcrEngine` languages and checks [requiredLanguages] cleanly.
     * Never throws; returns a structured [WinRtOcrReadiness] even on non-Windows hosts or when
     * language capability packs (e.g. `zh-Hans-CN`) are missing.
     */
    fun queryReadiness(
        requiredLanguages: List<String> = DEFAULT_REQUIRED_LANGUAGES,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
    ): WinRtOcrReadiness {
        if (!isWindowsHost()) {
            return WinRtOcrReadiness(
                available = false,
                missingLanguages = requiredLanguages,
                errorMessage = "WinRT OCR is only available on Windows",
            )
        }
        return runCatching {
            val encoded = encodePowerShellScript(buildReadinessProbeScript())
            val output = commandRunner.runPowerShellEncoded(encoded, timeoutMs)
            if (output.exitCode != 0) {
                val detail = output.stderr.trim().ifEmpty { "PowerShell exited with code ${output.exitCode}" }
                WinRtOcrReadiness(
                    available = false,
                    missingLanguages = requiredLanguages,
                    errorMessage = detail,
                )
            } else {
                parseReadinessOutput(output.stdout, requiredLanguages)
            }
        }.getOrElse { error ->
            logger.warn(error) { "WinRT OCR readiness probe failed" }
            WinRtOcrReadiness(
                available = false,
                missingLanguages = requiredLanguages,
                errorMessage = error.message ?: error::class.simpleName,
            )
        }
    }

    /**
     * Recognizes text from [imageFile] using the specified WinRT OCR [languageTag].
     * Fails cleanly with a descriptive error if the host is not Windows or the language pack is
     * not installed.
     */
    fun recognizeImage(
        imageFile: File,
        languageTag: String = "en-US",
        timeoutMs: Long = 20_000L,
    ): Result<String> {
        if (!isWindowsHost()) {
            return Result.failure(UnsupportedOperationException("WinRT OCR is only available on Windows"))
        }
        if (!imageFile.isFile) {
            return Result.failure(IllegalArgumentException("Image file does not exist: ${imageFile.absolutePath}"))
        }
        return runCatching {
            val encoded = encodePowerShellScript(buildRecognizeImageScript(imageFile.absolutePath, languageTag))
            val output = commandRunner.runPowerShellEncoded(encoded, timeoutMs)
            if (output.exitCode != 0) {
                val detail = output.stderr.trim().ifEmpty { "WinRT OCR failed with exit code ${output.exitCode}" }
                throw IllegalStateException(detail)
            }
            output.stdout.trimEnd('\r', '\n')
        }
    }
}

private object DefaultWinRtOcrCommandRunner : WinRtOcrCommandRunner {
    override fun runPowerShellEncoded(
        encodedCommand: String,
        timeoutMs: Long,
    ): WinRtOcrCommandOutput {
        val process =
            ProcessBuilder(
                "powershell.exe",
                "-NoProfile",
                "-NonInteractive",
                "-ExecutionPolicy",
                "Bypass",
                "-EncodedCommand",
                encodedCommand,
            ).start()
        var stdout = ""
        var stderr = ""
        val stdoutThread =
            Thread {
                stdout =
                    runCatching {
                        process.inputStream
                            .bufferedReader(
                                Charsets.UTF_8,
                            ).use { it.readText() }
                    }.getOrDefault("")
            }.apply {
                isDaemon = true
                start()
            }
        val stderrThread =
            Thread {
                stderr =
                    runCatching {
                        process.errorStream
                            .bufferedReader(
                                Charsets.UTF_8,
                            ).use { it.readText() }
                    }.getOrDefault("")
            }.apply {
                isDaemon = true
                start()
            }
        val finished = process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
        if (!finished) {
            process.destroyForcibly()
            stdoutThread.join(1_000L)
            stderrThread.join(1_000L)
            return WinRtOcrCommandOutput(
                exitCode = -1,
                stdout = stdout,
                stderr = "WinRT OCR probe timed out after ${timeoutMs}ms",
            )
        }
        stdoutThread.join(2_000L)
        stderrThread.join(2_000L)
        return WinRtOcrCommandOutput(
            exitCode = process.exitValue(),
            stdout = stdout,
            stderr = stderr,
        )
    }
}
