package com.destroyedteam.nemessixpaste.cli

import com.destroyedteam.nemessixpaste.cli.commands.EXIT_CODE_USAGE
import com.destroyedteam.nemessixpaste.cli.platform.configurePlatformConsole
import com.destroyedteam.nemessixpaste.cli.platform.resolvePlatformArgs
import com.github.ajalt.clikt.core.CliktError
import com.github.ajalt.clikt.core.UsageError
import com.github.ajalt.clikt.core.parse
import kotlin.system.exitProcess

fun main(args: Array<String>) {
    configurePlatformConsole()
    val effectiveArgs = resolvePlatformArgs(args)
    val command = NemessixPasteCommand()
    try {
        command.parse(effectiveArgs)
    } catch (e: CliktError) {
        command.echoFormattedHelp(e)
        exitProcess(exitCodeForCliktError(e))
    }
}

/**
 * Clikt's default status code for a usage error is 1, but the CLI's
 * documented contract reserves 2 for usage errors (1 = generic error,
 * 3 = app not running). Remap unless a specific code was set.
 */
internal fun exitCodeForCliktError(e: CliktError): Int =
    if (e is UsageError && e.statusCode == 1) EXIT_CODE_USAGE else e.statusCode

/**
 * Converts a full process argv vector (`argv[0]` = executable name,
 * `argv[1..]` = CLI arguments) into the argument array expected by Clikt.
 * Falls back to [fallbackArgs] only when the raw vector is empty (e.g. an
 * OS call failed); a single-element vector (`argv[0]` only) legitimately
 * yields an empty argument array.
 */
internal fun extractCliArgumentsFromWideArgv(
    rawArgv: List<String>,
    fallbackArgs: Array<String>,
): Array<String> {
    if (rawArgv.isEmpty()) return fallbackArgs
    return rawArgv.drop(1).toTypedArray()
}
