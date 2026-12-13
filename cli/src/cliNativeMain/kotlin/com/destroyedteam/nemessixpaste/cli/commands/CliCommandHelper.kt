package com.destroyedteam.nemessixpaste.cli.commands

import com.destroyedteam.nemessixpaste.cli.CliContext
import com.destroyedteam.nemessixpaste.cli.api.AppNotRunningException
import com.destroyedteam.nemessixpaste.cli.api.CLI_API_VERSION
import com.destroyedteam.nemessixpaste.cli.api.CliClient
import com.destroyedteam.nemessixpaste.cli.api.CliClientException
import com.destroyedteam.nemessixpaste.cli.cliCommandName
import com.destroyedteam.nemessixpaste.cli.platform.AppLiveness
import com.destroyedteam.nemessixpaste.cli.platform.AppReadinessChecker
import com.destroyedteam.nemessixpaste.cli.platform.CliAppPathProvider
import com.destroyedteam.nemessixpaste.cli.platform.CliConfigReader
import com.destroyedteam.nemessixpaste.cli.platform.NativePlatformPathProvider
import com.destroyedteam.nemessixpaste.cli.platform.createAppLauncher
import com.destroyedteam.nemessixpaste.cli.platform.createNativePlatformPathProvider
import com.destroyedteam.nemessixpaste.cli.platform.isGuiEnvironment
import com.destroyedteam.nemessixpaste.cli.platform.userDataDirOverride
import com.github.ajalt.clikt.core.CliktCommand
import com.github.ajalt.clikt.core.ProgramResult
import com.github.ajalt.clikt.core.UsageError
import com.github.ajalt.clikt.core.terminal
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlin.experimental.ExperimentalNativeApi
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/** Scripts can rely on this exit code to mean "NemessixPaste is not running". */
const val EXIT_CODE_APP_NOT_RUNNING = 3

/** Invalid arguments or options (Clikt usage errors are remapped to this in main). */
const val EXIT_CODE_USAGE = 2

/**
 * Maps an unhandled [CliClientException] to the CLI exit-code contract:
 * HTTP 400 (bad request / invalid parameter) is a usage error (2); all
 * other HTTP or transport errors exit with generic error (1).
 */
internal fun exitCodeForCliClientException(e: CliClientException): Int = if (e.statusCode == 400) EXIT_CODE_USAGE else 1

/**
 * A UsageError thrown from run() carries no parse context, so Clikt would
 * render the ROOT command's help with it; attach this command's own context
 * so the error shows the subcommand's usage instead.
 */
fun CliktCommand.usageError(message: String): UsageError = UsageError(message).also { it.context = currentContext }

val cliJson =
    Json {
        ignoreUnknownKeys = true
        prettyPrint = true
    }

/**
 * Runs [block] with a connected [CliClient]. Every command goes through this:
 * it runs the D5 liveness sequence first (waiting out a starting app, and
 * offering to launch a stopped one — see [ensureAppRunning]), surfaces
 * "app not running" uniformly, and warns (without failing) when the CLI and
 * app disagree on the API version.
 *
 * If the app goes away mid-command, the connection failure means the request
 * never reached it, so after re-running the liveness sequence the command is
 * retried once.
 *
 * With [persistentReconnect] (long-lived streaming commands: `watch`) the
 * retry budget is time-aware instead: an attempt that ran for at least
 * [RETRY_BUDGET_RESET_THRESHOLD] before failing counts as a fresh failure and
 * earns a new retry. That lets the stream survive any number of app restarts
 * spread over hours, while a rapid crash loop still exhausts the budget after
 * one retry — important with --start, which would otherwise relaunch a
 * crashing app forever. One-shot commands keep the plain single retry.
 */
fun CliktCommand.runCli(
    persistentReconnect: Boolean = false,
    block: suspend (CliClient) -> Unit,
) {
    runBlocking {
        val configReader = CliConfigReader(createNativePlatformPathProvider())
        val readinessChecker = AppReadinessChecker(configReader)
        ensureAppRunning(readinessChecker)
        var retriedAfterRestart = false
        var versionWarningShown = false
        var devNoticeShown = false
        while (true) {
            if (!devNoticeShown) {
                devNoticeShown = noteDevEndpointIfActive(configReader)
            }
            var client: CliClient? = null
            val attemptStart = TimeSource.Monotonic.markNow()
            try {
                client = CliClient(configReader)
                if (!versionWarningShown) {
                    versionWarningShown = warnOnApiVersionMismatch(client)
                }
                block(client)
                return@runBlocking
            } catch (e: ProgramResult) {
                throw e
            } catch (e: AppNotRunningException) {
                if (persistentReconnect && attemptStart.elapsedNow() >= RETRY_BUDGET_RESET_THRESHOLD) {
                    retriedAfterRestart = false
                }
                if (retriedAfterRestart) {
                    echo("Error: ${e.message}", err = true)
                    throw ProgramResult(EXIT_CODE_APP_NOT_RUNNING)
                }
                retriedAfterRestart = true
                ensureAppRunning(readinessChecker)
            } catch (e: CliClientException) {
                echo("Error: ${e.message}", err = true)
                throw ProgramResult(exitCodeForCliClientException(e))
            } catch (e: Exception) {
                echo("Error: ${e.message}", err = true)
                throw ProgramResult(1)
            } finally {
                client?.close()
            }
        }
    }
}

/**
 * An attempt that survived this long was genuinely connected, not bouncing
 * off a dead socket; its eventual failure resets the single-retry budget.
 */
private val RETRY_BUDGET_RESET_THRESHOLD = 30.seconds

/**
 * D5 unified pre-flight: running → proceed; starting (endpoint file present,
 * pid alive, socket not answering yet) → wait for readiness; not running →
 * offer to launch (see [startApp]). Throws [ProgramResult] when the command
 * cannot proceed.
 */
private suspend fun CliktCommand.ensureAppRunning(readinessChecker: AppReadinessChecker) {
    when (readinessChecker.probe()) {
        AppLiveness.RUNNING -> Unit
        AppLiveness.STARTING -> {
            echo("NemessixPaste is starting; waiting for it to become ready...", err = true)
            if (!readinessChecker.waitForAppReady()) {
                echo(
                    "Error: Timed out waiting for NemessixPaste to become ready. " +
                        "Please check the application manually.",
                    err = true,
                )
                throw ProgramResult(1)
            }
        }
        AppLiveness.NOT_RUNNING -> startApp(readinessChecker)
    }
}

/**
 * Launch consent follows the --start / --no-start tri-state: forced yes,
 * forced no, or (the default) a TTY prompt. A non-interactive caller is never
 * blocked on input: it fails fast with [EXIT_CODE_APP_NOT_RUNNING].
 */
@OptIn(ExperimentalNativeApi::class)
private suspend fun CliktCommand.startApp(readinessChecker: AppReadinessChecker) {
    // With the user-data dir overridden, auto-launch would start the
    // installed app, which writes its endpoint file to the production path —
    // the CLI would then wait forever on the overridden path. The target
    // (usually a dev instance via `./gradlew app:run`) must be started by hand.
    userDataDirOverride()?.let { override ->
        echo(
            "Error: NemessixPaste is not running at $override " +
                "(set via ${NativePlatformPathProvider.USER_DATA_DIR_ENV}). " +
                "Start that instance yourself, e.g. './gradlew app:run' for a dev build.",
            err = true,
        )
        throw ProgramResult(EXIT_CODE_APP_NOT_RUNNING)
    }
    // No graphical session (Linux server without DISPLAY/WAYLAND_DISPLAY):
    // the same app is launched as a headless daemon instead of the GUI.
    // createAppLauncher owns that decision; headless here only picks the prompt.
    val guiEnvironment = isGuiEnvironment()
    val headless = !guiEnvironment
    if (!consentToStart(headless)) {
        throw ProgramResult(EXIT_CODE_APP_NOT_RUNNING)
    }
    val starter =
        AppAutoStarter(
            createAppLauncher(CliAppPathProvider(), guiEnvironment = guiEnvironment),
            readinessChecker,
        )
    val started = starter.startAndWait { message -> echo(message, err = true) }
    if (!started) {
        throw ProgramResult(1)
    }
}

private fun CliktCommand.consentToStart(headless: Boolean): Boolean =
    when (currentContext.findObject<CliContext>()?.autoStart) {
        true -> true
        false -> {
            echo("Error: NemessixPaste is not running.", err = true)
            false
        }
        null -> {
            if (terminal.terminalInfo.inputInteractive) {
                val confirmed = promptStartConfirmation(headless)
                if (!confirmed) {
                    echo("Error: NemessixPaste is not running.", err = true)
                }
                confirmed
            } else {
                echo(
                    "Error: NemessixPaste is not running. " +
                        "Use '$cliCommandName --start <command>' to launch it automatically.",
                    err = true,
                )
                false
            }
        }
    }

/**
 * Hand-rolled instead of Mordant's YesNoPrompt so the prompt goes to stderr:
 * stdout must stay pipe-clean even when stdin is a TTY but stdout is
 * redirected (e.g. `nemessixpaste --json paste > out`).
 */
private fun CliktCommand.promptStartConfirmation(headless: Boolean): Boolean {
    val prompt =
        if (headless) {
            "NemessixPaste is not running. Start the headless daemon now? [Y/n]: "
        } else {
            "NemessixPaste is not running. Start it now? [Y/n]: "
        }
    while (true) {
        echo(prompt, trailingNewline = false, err = true)
        val answer = readlnOrNull()?.trim()?.lowercase() ?: return false
        when (answer) {
            "", "y", "yes" -> return true
            "n", "no" -> return false
            else -> echo("Please answer y or n.", err = true)
        }
    }
}

/**
 * One-line stderr note when the liveness probe fell back to a dev instance
 * (see AppReadinessChecker), so unexpected-looking output is explainable.
 * Returns true when the note was emitted, so callers can avoid repeats.
 */
internal fun CliktCommand.noteDevEndpointIfActive(configReader: CliConfigReader): Boolean {
    if (!configReader.devEndpointActive) return false
    echo("Note: talking to a dev NemessixPaste instance (./gradlew app:run).", err = true)
    return true
}

/** Returns true when a warning was emitted, so callers can avoid repeats. */
internal fun CliktCommand.warnOnApiVersionMismatch(client: CliClient): Boolean {
    if (!client.hasApiVersionMismatch()) return false
    echo(
        "Warning: CLI API version $CLI_API_VERSION does not match the running " +
            "app's version ${client.endpoint.apiVersion}; consider updating both.",
        err = true,
    )
    return true
}

@OptIn(ExperimentalForeignApi::class)
fun formatRelativeTime(epochMillis: Long): String {
    val now = platform.posix.time(null) * 1000L
    val diff = now - epochMillis
    val seconds = diff / 1000
    val minutes = seconds / 60
    val hours = minutes / 60
    val days = hours / 24

    return when {
        seconds < 60 -> "${seconds}s ago"
        minutes < 60 -> "${minutes}m ago"
        hours < 24 -> "${hours}h ago"
        days < 30 -> "${days}d ago"
        else -> {
            val months = days / 30
            "${months}mo ago"
        }
    }
}

fun formatSize(bytes: Long): String =
    when {
        bytes < 1024 -> "${bytes}B"
        bytes < 1024 * 1024 -> "${bytes / 1024}KB"
        bytes < 1024 * 1024 * 1024 -> "${bytes / (1024 * 1024)}MB"
        else -> "${bytes / (1024 * 1024 * 1024)}GB"
    }
