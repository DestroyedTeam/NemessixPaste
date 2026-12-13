package com.destroyedteam.nemessixpaste.cli.commands

import com.destroyedteam.nemessixpaste.cli.api.CliClientException
import com.destroyedteam.nemessixpaste.cli.exitCodeForCliktError
import com.destroyedteam.nemessixpaste.cli.extractCliArgumentsFromWideArgv
import com.github.ajalt.clikt.core.UsageError
import com.github.ajalt.clikt.core.parse
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class CliTypeAndExitCodeTest {

    @Test
    fun historyRejectsInvalidTypeWithUsageErrorMappingToExitTwo() {
        val error =
            assertFailsWith<UsageError> {
                HistoryCommand().parse(listOf("--type", "bogus"))
            }
        assertEquals(EXIT_CODE_USAGE, exitCodeForCliktError(error))
        assertEquals(2, exitCodeForCliktError(error))
    }

    @Test
    fun watchRejectsInvalidTypeWithUsageErrorMappingToExitTwo() {
        val error =
            assertFailsWith<UsageError> {
                WatchCommand().parse(listOf("--type", "bogus"))
            }
        assertEquals(EXIT_CODE_USAGE, exitCodeForCliktError(error))
        assertEquals(2, exitCodeForCliktError(error))
    }

    @Test
    fun pickRejectsInvalidTypeWithUsageErrorMappingToExitTwo() {
        val error =
            assertFailsWith<UsageError> {
                PickCommand().parse(listOf("--type", "bogus"))
            }
        assertEquals(EXIT_CODE_USAGE, exitCodeForCliktError(error))
        assertEquals(2, exitCodeForCliktError(error))
    }

    @Test
    fun historyAcceptsAllSupportedTypesCaseInsensitively() {
        var parsedTypes: List<String> = emptyList()
        val command = HistoryCommand { parsedTypes = types }
        command.parse(
            listOf(
                "--type",
                "TEXT",
                "--type",
                "Link",
                "--type",
                "IMAGE",
                "--type",
                "File",
                "--type",
                "HTML",
                "--type",
                "RTF",
                "--type",
                "CoLoR",
            ),
        )
        assertEquals(
            listOf("text", "link", "image", "file", "html", "rtf", "color"),
            parsedTypes,
        )
    }

    @Test
    fun watchAcceptsAllSupportedTypesCaseInsensitively() {
        var parsedTypes: List<String> = emptyList()
        val command = WatchCommand { parsedTypes = types }
        command.parse(
            listOf(
                "-t",
                "TEXT",
                "-t",
                "Link",
                "-t",
                "IMAGE",
                "-t",
                "File",
                "-t",
                "HTML",
                "-t",
                "RTF",
                "-t",
                "CoLoR",
            ),
        )
        assertEquals(
            listOf("text", "link", "image", "file", "html", "rtf", "color"),
            parsedTypes,
        )
    }

    @Test
    fun pickAcceptsAllSupportedTypesCaseInsensitively() {
        var parsedTypes: List<String> = emptyList()
        val command = PickCommand { parsedTypes = types }
        command.parse(
            listOf(
                "-t",
                "TEXT",
                "-t",
                "Link",
                "-t",
                "IMAGE",
                "-t",
                "File",
                "-t",
                "HTML",
                "-t",
                "RTF",
                "-t",
                "CoLoR",
            ),
        )
        assertEquals(
            listOf("text", "link", "image", "file", "html", "rtf", "color"),
            parsedTypes,
        )
    }

    @Test
    fun extractCliArgumentsFromWideArgvSkipsExecutableAndPreservesUnicode() {
        val rawArgv =
            listOf(
                """C:\Program Files\NemessixPaste\nemessixpaste-cli.exe""",
                "history",
                "中文搜索词",
                "🚀测试",
                "quoted value with spaces",
            )
        val fallback = arrayOf("garbled")

        assertContentEquals(
            arrayOf("history", "中文搜索词", "🚀测试", "quoted value with spaces"),
            extractCliArgumentsFromWideArgv(rawArgv, fallback),
        )
    }

    @Test
    fun extractCliArgumentsFromWideArgvHandlesEmptyAndArgvZeroOnly() {
        val fallback = arrayOf("status")

        assertContentEquals(
            fallback,
            extractCliArgumentsFromWideArgv(emptyList(), fallback),
        )
        assertContentEquals(
            emptyArray(),
            extractCliArgumentsFromWideArgv(listOf("nemessixpaste-cli.exe"), fallback),
        )
    }

    @Test
    fun exitCodeForCliClientExceptionMapsBadRequestToUsageAndOthersToGenericError() {
        assertEquals(
            EXIT_CODE_USAGE,
            exitCodeForCliClientException(CliClientException("Unknown tag", statusCode = 400)),
        )
        assertEquals(
            1,
            exitCodeForCliClientException(CliClientException("Not found", statusCode = 404)),
        )
        assertEquals(
            1,
            exitCodeForCliClientException(CliClientException("Conflict", statusCode = 409)),
        )
        assertEquals(
            1,
            exitCodeForCliClientException(CliClientException("Server error", statusCode = 500)),
        )
        assertEquals(
            1,
            exitCodeForCliClientException(CliClientException("Transport failure", statusCode = null)),
        )
    }
}
