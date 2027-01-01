package dev.scouterctl.cli

import picocli.CommandLine
import picocli.CommandLine.Help
import picocli.CommandLine.Model.CommandSpec

private const val COMMAND_COLUMN_WIDTH = 18

internal fun Cli.configureHelp(command: CommandLine) {
    val ansi = if (System.console() == null || System.getenv("NO_COLOR") != null) Help.Ansi.OFF else Help.Ansi.AUTO
    command.setColorScheme(Help.defaultColorScheme(ansi))
    command.setHelpFactory { root, colors -> Help(helpSpec(root, words.joinToString(" ")), colors) }
}

private fun helpSpec(root: CommandSpec, name: String): CommandSpec {
    val guide = commandGuides[name]
    val children = commandGuides.values.filter { it.name.startsWith("$name ") }
    val help = CommandSpec.create().name(if (guide == null) "scouterctl" else "scouterctl $name")
    val usage = help.usageMessage().optionListHeading("Options:%n").sortOptions(false)
    if (guide != null) {
        val footer = listOf("  scouterctl ${guide.example}") + if (children.isEmpty()) {
            emptyList()
        } else {
            listOf("", "Subcommands:") + children.map { "  ${it.name.padEnd(COMMAND_COLUMN_WIDTH)} ${it.description}" }
        }
        (listOf(guide.description) + guide.notes).toTypedArray().let(usage::description)
        usage.footerHeading("%nExample:%n")
        footer.toTypedArray().let(usage::footer)
        root.options().filter {
            it.usageHelp() || it.versionHelp() || it.longestName() in guide.allowed
        }.forEach { option ->
            help.addOption(option.toBuilder().required(option.longestName() in guide.required).build())
        }
    } else {
        val entries = if (name.isEmpty()) commandGuides.values else children
        if (entries.isEmpty()) return root
        usage.customSynopsis("scouterctl ${if (name.isEmpty()) "COMMAND" else "$name COMMAND"} [OPTIONS]")
        val description = if (name.isEmpty()) root.usageMessage().description() else arrayOf("Scouter $name commands.")
        description.let(usage::description)
        val footer = entries.map { "  ${it.name.padEnd(COMMAND_COLUMN_WIDTH)} ${it.description}" } +
            listOf("", "Use scouterctl COMMAND --help for required options, accepted options and an example.")
        usage.footerHeading("%nCommands:%n")
        footer.toTypedArray().let(usage::footer)
        root.options().filter { it.usageHelp() || it.versionHelp() }.forEach { help.addOption(it.toBuilder().build()) }
    }
    return help
}
