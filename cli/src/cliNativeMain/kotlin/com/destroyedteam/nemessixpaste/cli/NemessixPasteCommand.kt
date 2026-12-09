package com.destroyedteam.nemessixpaste.cli

import com.destroyedteam.nemessixpaste.cli.commands.ConfigCommand
import com.destroyedteam.nemessixpaste.cli.commands.CopyCommand
import com.destroyedteam.nemessixpaste.cli.commands.DeleteCommand
import com.destroyedteam.nemessixpaste.cli.commands.DevicesCommand
import com.destroyedteam.nemessixpaste.cli.commands.EditCommand
import com.destroyedteam.nemessixpaste.cli.commands.GroupCommand
import com.destroyedteam.nemessixpaste.cli.commands.HistoryCommand
import com.destroyedteam.nemessixpaste.cli.commands.PairCommand
import com.destroyedteam.nemessixpaste.cli.commands.PasteCommand
import com.destroyedteam.nemessixpaste.cli.commands.PickCommand
import com.destroyedteam.nemessixpaste.cli.commands.StatusCommand
import com.destroyedteam.nemessixpaste.cli.commands.TagsCommand
import com.destroyedteam.nemessixpaste.cli.commands.TokenCommand
import com.destroyedteam.nemessixpaste.cli.commands.VersionCommand
import com.destroyedteam.nemessixpaste.cli.commands.WatchCommand
import com.destroyedteam.nemessixpaste.cli.commands.copyToNemessixPaste
import com.destroyedteam.nemessixpaste.cli.commands.readPipedStdinOrFail
import com.destroyedteam.nemessixpaste.cli.commands.usageError
import com.destroyedteam.nemessixpaste.cli.platform.readAllStdin
import com.github.ajalt.clikt.completion.completionOption
import com.github.ajalt.clikt.core.CliktCommand
import com.github.ajalt.clikt.core.Context
import com.github.ajalt.clikt.core.obj
import com.github.ajalt.clikt.core.subcommands
import com.github.ajalt.clikt.core.terminal
import com.github.ajalt.clikt.parameters.options.flag
import com.github.ajalt.clikt.parameters.options.option
import com.github.ajalt.clikt.parameters.options.switch
import kotlin.experimental.ExperimentalNativeApi

/**
 * The name users actually invoke, shown in usage/help output and hints. On
 * Windows uses the `nemessixpaste-cli` execution alias; on macOS/Linux the
 * terminal command is `nemessixpaste` (a symlink to the bundled CLI binary).
 */
@OptIn(ExperimentalNativeApi::class)
internal val cliCommandName: String =
    if (Platform.osFamily == OsFamily.WINDOWS) "nemessixpaste-cli" else "nemessixpaste"

class NemessixPasteCommand(
    /** Injectable so tests of the implicit-copy path never touch real stdin. */
    private val stdinReader: () -> String = ::readAllStdin,
    private val pairCommandFactory: () -> CliktCommand = { PairCommand() },
    private val groupCommandFactory: () -> CliktCommand = { GroupCommand() },
) : CliktCommand(name = cliCommandName) {

    /** Lets a bare invocation with piped stdin behave as `copy`. */
    override val invokeWithoutSubcommand: Boolean get() = true

    override fun aliases(): Map<String, List<String>> =
        mapOf(
            "c" to listOf("copy"),
            "p" to listOf("paste"),
            "h" to listOf("history"),
        )

    override fun help(context: Context): String =
        "NemessixPaste CLI - interact with your local NemessixPaste application. " +
            "When input is piped and no command is given, behaves as `copy`: " +
            "`git log | $cliCommandName` copies the log."

    override fun helpEpilog(context: Context): String =
        "Command aliases: c = copy, p = paste, h = history.\n\n" +
            "Exit codes: 0 success, 1 error, 2 usage error, 3 NemessixPaste not running."

    val json by option("--json", help = "Output in JSON format for machine consumption").flag()

    val autoStart by option(
        help =
            "When NemessixPaste is not running: --start launches it without asking, --no-start " +
                "never launches it. Default is to ask on an interactive terminal and to fail " +
                "with exit code 3 otherwise.",
    ).switch(
        "--start" to true,
        "--no-start" to false,
    )

    override fun run() {
        val cliContext = CliContext(json = json, autoStart = autoStart)
        currentContext.obj = cliContext
        if (currentContext.invokedSubcommand != null) return
        // No subcommand: piped stdin means an implicit `copy`; an interactive
        // terminal keeps the pre-invokeWithoutSubcommand usage-error behavior
        if (terminal.terminalInfo.inputInteractive) {
            throw usageError("missing command (pipe input via stdin to copy it without one)")
        }
        copyToNemessixPaste(readPipedStdinOrFail(stdinReader), jsonOutput = cliContext.json)
    }

    init {
        completionOption()
        subcommands(
            StatusCommand(),
            PasteCommand(),
            HistoryCommand(),
            PickCommand(),
            CopyCommand(),
            EditCommand(),
            DeleteCommand(),
            DevicesCommand(),
            pairCommandFactory(),
            groupCommandFactory(),
            TokenCommand(),
            ConfigCommand(),
            TagsCommand(),
            VersionCommand(),
            WatchCommand(),
        )
    }
}

data class CliContext(
    val json: Boolean = false,
    /** Tri-state launch consent: true = always start, false = never, null = ask. */
    val autoStart: Boolean? = null,
)
