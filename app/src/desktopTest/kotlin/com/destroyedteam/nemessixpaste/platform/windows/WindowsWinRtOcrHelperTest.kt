package com.destroyedteam.nemessixpaste.platform.windows

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WindowsWinRtOcrHelperTest {

    @Test
    fun `reports en-US installed and surfaces missing zh-Hans-CN capability pack without throwing`() {
        val helper =
            WindowsWinRtOcrHelper(
                isWindowsHost = { true },
                commandRunner = { _, _ ->
                    WinRtOcrCommandOutput(
                        exitCode = 0,
                        stdout = "MAX_DIM=10000\r\nLANG=en-US\tEnglish (United States)\r\n",
                    )
                },
            )

        val readiness = helper.queryReadiness()

        assertTrue(readiness.available)
        assertEquals(10_000, readiness.maxImageDimension)
        assertTrue(readiness.supportsLanguage("en-US"))
        assertTrue(readiness.supportsLanguage("en"))
        assertFalse(readiness.supportsLanguage("zh-Hans-CN"))
        assertEquals(listOf("zh-Hans-CN"), readiness.missingLanguages)
        assertEquals(
            "Language.OCR~~~zh-CN~0.0.1.0",
            readiness.missingCapabilityHints["zh-Hans-CN"],
        )
        assertNull(readiness.errorMessage)
    }

    @Test
    fun `matches zh-CN and zh-Hans-CN aliases without conflating zh-Hant-TW`() {
        val helper =
            WindowsWinRtOcrHelper(
                isWindowsHost = { true },
                commandRunner = { _, _ ->
                    WinRtOcrCommandOutput(
                        exitCode = 0,
                        stdout =
                            "MAX_DIM=10000\n" +
                                "LANG=zh-Hans-CN\tChinese (Simplified, China)\n" +
                                "LANG=en-US\tEnglish (United States)\n",
                    )
                },
            )

        val readiness = helper.queryReadiness(listOf("zh-CN", "en-US", "zh-Hant-TW"))

        assertTrue(readiness.available)
        assertTrue(readiness.supportsLanguage("zh-CN"))
        assertTrue(readiness.supportsLanguage("zh-Hans-CN"))
        assertTrue(readiness.supportsLanguage("en-US"))
        assertFalse(readiness.supportsLanguage("zh-Hant-TW"))
        assertEquals(listOf("zh-Hant-TW"), readiness.missingLanguages)
        assertEquals("Language.OCR~~~zh-TW~0.0.1.0", readiness.missingCapabilityHints["zh-Hant-TW"])
    }

    @Test
    fun `degrades cleanly on non-Windows hosts and on PowerShell failure or exception`() {
        val nonWin =
            WindowsWinRtOcrHelper(
                isWindowsHost = { false },
                commandRunner = { _, _ -> error("must not execute on non-Windows") },
            )
        val nonWinReadiness = nonWin.queryReadiness()
        assertFalse(nonWinReadiness.available)
        assertNotNull(nonWinReadiness.errorMessage)
        assertEquals(WindowsWinRtOcrHelper.DEFAULT_REQUIRED_LANGUAGES, nonWinReadiness.missingLanguages)

        val failingWin =
            WindowsWinRtOcrHelper(
                isWindowsHost = { true },
                commandRunner = {
                    _,
                    _,
                    ->
                    WinRtOcrCommandOutput(exitCode = 1, stdout = "", stderr = "WinRT unavailable")
                },
            )
        val failReadiness = failingWin.queryReadiness()
        assertFalse(failReadiness.available)
        assertEquals("WinRT unavailable", failReadiness.errorMessage)

        val throwingWin =
            WindowsWinRtOcrHelper(
                isWindowsHost = { true },
                commandRunner = { _, _ -> throw IllegalStateException("spawn blocked") },
            )
        val throwReadiness = throwingWin.queryReadiness()
        assertFalse(throwReadiness.available)
        assertEquals("spawn blocked", throwReadiness.errorMessage)
    }

    @Test
    fun `recognizeImage validates file existence and returns trimmed OCR text`() {
        val tempImg = Files.createTempFile("winrt-ocr-test-", ".png").toFile()
        try {
            val helper =
                WindowsWinRtOcrHelper(
                    isWindowsHost = { true },
                    commandRunner = { _, _ -> WinRtOcrCommandOutput(exitCode = 0, stdout = "Hello OCR\nLine 2\r\n") },
                )
            val ok = helper.recognizeImage(tempImg, "en-US")
            assertTrue(ok.isSuccess)
            assertEquals("Hello OCR\nLine 2", ok.getOrThrow())

            val missing = helper.recognizeImage(tempImg.resolveSibling("does-not-exist.png"), "en-US")
            assertTrue(missing.isFailure)
        } finally {
            tempImg.delete()
        }
    }
}
