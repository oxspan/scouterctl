package dev.scouterctl.bootstrap

import dev.scouterctl.adapters.collector.CollectorSource
import dev.scouterctl.adapters.files.CaptureStore
import dev.scouterctl.adapters.files.ContextStore
import dev.scouterctl.adapters.files.CounterCaptureStore
import dev.scouterctl.adapters.files.EvidenceStore
import dev.scouterctl.cli.CaptureStores
import dev.scouterctl.cli.Cli
import dev.scouterctl.cli.CommandDispatcher
import dev.scouterctl.cli.ContextCommands
import dev.scouterctl.cli.JsonOutput
import dev.scouterctl.cli.OfflineCommands
import dev.scouterctl.cli.OnlineCommands
import dev.scouterctl.cli.TerminalPasswordInput
import dev.scouterctl.cli.argumentFailure
import dev.scouterctl.cli.configureHelp
import dev.scouterctl.core.ErrorCode
import dev.scouterctl.core.OperationFailure
import picocli.CommandLine
import java.io.PrintStream
import java.nio.file.Path
import kotlin.system.exitProcess

fun runCli(args: Array<String>) {
    val output = JsonOutput(PrintStream(System.out, true, Charsets.UTF_8))
    val contexts = { ContextStore(configPath()) }
    val dispatcher = CommandDispatcher(
        ContextCommands(contexts, output),
        OfflineCommands(::EvidenceStore, output),
        OnlineCommands(
            contexts,
            { endpoint, password -> CollectorSource.connect(endpoint, password, BuildInfo.version) },
            CaptureStores(::CaptureStore, ::EvidenceStore, ::CounterCaptureStore),
            TerminalPasswordInput(),
            output,
        ),
    )
    val cli = Cli(dispatcher, output)
    val command = CommandLine(cli)
    cli.configureHelp(command)
    command.commandSpec.version("scouterctl ${BuildInfo.version}")
    command.setParameterExceptionHandler { error, _ -> output.failure(argumentFailure(error)) }
    exitProcess(args.let(command::execute))
}

private fun configPath(): Path {
    val explicit = System.getenv("SCOUTERCTL_CONFIG")
    if (explicit != null) {
        if (explicit.isBlank()) throw OperationFailure(ErrorCode.INVALID_ARGUMENT, "SCOUTERCTL_CONFIG must name a file")
        return Path.of(explicit).toAbsolutePath()
    }
    val xdg = System.getenv("XDG_CONFIG_HOME")?.takeIf { it.isNotBlank() }
    val base = if (xdg != null) Path.of(xdg) else Path.of(System.getProperty("user.home"), ".config")
    if (!base.isAbsolute) throw OperationFailure(ErrorCode.INVALID_ARGUMENT, "XDG_CONFIG_HOME must be absolute")
    return base.resolve("scouterctl/config.json")
}
