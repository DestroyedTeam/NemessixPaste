package com.destroyedteam.nemessixpaste.cli.platform

import com.destroyedteam.nemessixpaste.cli.extractCliArgumentsFromWideArgv
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.toKStringFromUtf16
import kotlinx.cinterop.value
import platform.windows.CP_UTF8
import platform.windows.CommandLineToArgvW
import platform.windows.GetCommandLineW
import platform.windows.LocalFree
import platform.windows.SetConsoleCP
import platform.windows.SetConsoleOutputCP

/**
 * Switches the Windows console input and output code pages to UTF-8 (65001)
 * so non-ASCII text (e.g. CJK search terms and paste previews) is neither
 * garbled on output nor corrupted on interactive input.
 */
@OptIn(ExperimentalForeignApi::class)
internal fun configurePlatformConsole() {
    SetConsoleOutputCP(CP_UTF8.toUInt())
    SetConsoleCP(CP_UTF8.toUInt())
}

/**
 * Reads the process command line through the wide-character Windows API
 * (`GetCommandLineW` + `CommandLineToArgvW`) so non-ASCII arguments are
 * decoded losslessly as UTF-16 -> UTF-8 instead of passing through the
 * process ANSI code page used by Kotlin/Native's `main(args)`.
 */
@OptIn(ExperimentalForeignApi::class)
internal fun resolvePlatformArgs(fallbackArgs: Array<String>): Array<String> {
    val cmdLine = GetCommandLineW()?.toKStringFromUtf16() ?: return fallbackArgs
    return memScoped {
        val argc = alloc<IntVar>()
        val argv = CommandLineToArgvW(cmdLine, argc.ptr) ?: return fallbackArgs
        try {
            val count = argc.value
            if (count <= 0) return fallbackArgs
            val rawArgv =
                List(count) { index ->
                    argv[index]?.toKStringFromUtf16().orEmpty()
                }
            extractCliArgumentsFromWideArgv(rawArgv, fallbackArgs)
        } finally {
            LocalFree(argv)
        }
    }
}
