package com.fantamomo.git.rewriter.engine

import com.fantamomo.git.rewriter.engine.config.*
import com.fantamomo.git.rewriter.model.*
import com.fantamomo.git.rewriter.util.NoOpPath
import com.fantamomo.git.rewriter.util.StringReader
import java.nio.file.Path
import kotlin.io.path.Path
import kotlin.io.path.extension
import kotlin.io.path.readText

object ConfigParseEngine {

    // the "how to use" message
    const val USAGE = """
        Usage: git-rewriter [run] [options] [<repository>]
               git-rewriter validate <config.yml>...
               git-rewriter export [options] [--export-file <file>] [--export-format yaml|args]
               git-rewriter help

        Input → Scope → Rules → Output.
        <repository> defaults to the current directory; name a repository called like a
        command as ./name. Arguments of the form @file are replaced by the arguments in that file.

        Commands:
          run                            rewrite the history (the default; "run" may be left out)
          validate                       check config files and list every problem in them
          export                         write the configuration that the options and --config
                                         files add up to, as a config file or as arguments

        Config files:
              --config <file>            read settings from a YAML config file (repeatable)
          Sources apply in order: a later one replaces each setting it gives, so options after
          --config override the file, and the file overrides options before it. Within one
          source a setting may be given only once: two outputs on the command line are an
          error even with a --config between them; one in the file and one as option is not.

        Input (default: every branch and tag):
          -b, --branch <name>            read only this branch (repeatable)
              --up-to <rev>              read every commit up to <rev>

        Scope (default: every commit of the input):
              --range <from>..<to>       commits after <from> up to <to>; either end may be empty
              --since <date>             committed at or after <date>
              --until <date>             committed at or before <date>
              --author <regex>           author name or e-mail matches
              --committer <regex>        committer name or e-mail matches
              --message <regex>          commit message matches
              --path <glob>              commit changes a matching path
              --hash <prefix>            commit id starts with <prefix>
              --match <mode>             combine the matchers above: all (default), any,
                                         none, at-least:N, at-most:N, exactly:N
          <date> is 2026-01-31, 2026-01-31T12:00 or 2026-01-31T12:00:00Z.

        Rules (at least one; applied in order):
              --set-author "N <e>"       replace author
              --set-committer "N <e>"    replace committer
              --replace-message <regex> <replacement>
              --remove-path <glob>       remove files from the tree
              --mailmap <file>           map authors and committers through a .mailmap
              --drop                     remove the commit

        Rule settings (apply to the rule just before them; conditions are checked against
        the original commit, so earlier rules do not affect later conditions):
              --if-author <regex>        --if-committer <regex>   --if-message <regex>
              --if-path <glob>           --if-hash <prefix>
              --if-match <mode>          combine this rule's conditions, like --match
              --name <text>              name the rule (shown in messages, kept by export)

        Example: --set-author "X <x@new>" --if-author a@old --set-author "Y <y@new>" --if-author b@old

        Output (default: --in-place):
              --in-place                 move the input's refs
              --to-branch <name>         write the result to a new branch
          -o, --output <dir>             write the result into a new repository

        Options:
          -n, --dry-run, --no-dry-run    change nothing, only report (default: off)
          -v, --verbose, --no-verbose    report every rewritten commit (default: off)
              --backup, --no-backup      keep refs/original/* (default: on)
              --log-level <level>        debug, info, warning or error (default: info)
              --log-file <file>          append the log to <file> (default: git-rewriter.log)
              --no-log-file              write no log file
              --remove-empty-commits     remove commits with no changes (default: on)
              --no-remove-empty-commits  dont remove commits with no changes (might lead to empty commits)
              --commit-map <file>        map commit hashes to new ones (default: commit-map.yaml, supports: yaml, properties)
                                         commits that have been removed have an empty value
          -h, --help                     show this help

        Export (only with the export command):
              --export-file <file>       write to <file> instead of standard output
              --export-format <f>        yaml (default) or args; an --export-file ending in
                                         .args or .txt defaults to args (one option per line,
                                         usable as @file)
              --force                    overwrite an existing --export-file
          Only what was given is exported, so a partial configuration stays partial.
          Turn a config file into arguments: export --config c.yml --export-format args
    """.trimIndent()

    private enum class Command(val id: String) {
        RUN("run"), VALIDATE("validate"), EXPORT("export"), HELP("help");

        companion object {
            fun byId(id: String?) = entries.find { it.id == id }
        }
    }

    fun parse(args: Array<String>): ParsedConfig {
        val expanded = expandArgumentFiles(args.asList())
        val command = Command.byId(expanded.firstOrNull())
        val rest = if (command == null) expanded else expanded.drop(1)
        return when (command ?: Command.RUN) {
            Command.HELP -> ParsedConfig.Help
            Command.RUN -> {
                val parser = Parser(rest, exportCommand = false)
                if (!parser.parse()) ParsedConfig.Help else ParsedConfig.Run(parser.settings.toPlan())
            }

            Command.VALIDATE -> validate(rest)
            Command.EXPORT -> export(rest)
        }
    }

    fun readConfig(file: Path): ConfigLayer = YamlConfigReader.read(file)

    /** Replaces every `@file` argument with the shell-style arguments read from that file. */
    private fun expandArgumentFiles(args: List<String>): List<String> = args.flatMap { arg ->
        if (!arg.startsWith("@") || arg.length == 1) return@flatMap listOf(arg)
        val file = Path(arg.substring(1))
        val text = try {
            file.readText()
        } catch (e: Exception) {
            throw ConfigParseException("cannot read argument file '$file': ${e.message}", e)
        }
        try {
            StringReader(text).readArguments()
        } catch (e: IllegalArgumentException) {
            throw ConfigParseException("invalid argument file '$file': ${e.message}", e)
        }
    }

    private fun validate(args: List<String>): ParsedConfig {
        val files = mutableListOf<String>()
        var positionalOnly = false
        for (arg in args) when {
            positionalOnly || arg == "-" || !arg.startsWith("-") -> files += arg
            arg == "--" -> positionalOnly = true
            arg == "-h" || arg == "--help" -> return ParsedConfig.Help
            else -> throw ConfigParseException("unknown option '$arg' for validate (it takes only config files)")
        }
        if (files.isEmpty()) throw ConfigParseException("validate needs at least one config file, e.g. validate rewrite.yml")
        return ParsedConfig.Validate(files.map(::validateFile))
    }

    private fun validateFile(file: String): ValidationReport {
        val layer = try {
            readConfig(Path(file))
        } catch (e: ConfigFileException) {
            return ValidationReport(file, e.issues.map(ConfigIssue::toString), complete = false)
        }
        val problems = try {
            ConfigMerger().apply { merge(layer, ConfigSource.File(Path(file))) }.checkPartial()
            emptyList()
        } catch (e: ConfigParseException) {
            listOf(e.message.orEmpty())
        }
        return ValidationReport(file, problems, complete = layer.hasRules)
    }

    private fun export(args: List<String>): ParsedConfig {
        val parser = Parser(args, exportCommand = true)
        if (!parser.parse()) return ParsedConfig.Help
        val layer = parser.settings.merged
        if (layer.settings.isEmpty()) throw ConfigParseException("nothing to export: give options or --config files")
        parser.settings.checkPartial()

        val file = parser.exportFile
        val format = parser.exportFormat ?: when (file?.extension?.lowercase()) {
            "args", "txt" -> ConfigExporter.Format.ARGS
            else -> ConfigExporter.Format.YAML
        }
        val content = when (format) {
            ConfigExporter.Format.YAML -> ConfigExporter.toYaml(layer)
            ConfigExporter.Format.ARGS ->
                if (file != null) ConfigExporter.toArgumentFile(layer) else ConfigExporter.toCommandLine(layer) + "\n"
        }
        return ParsedConfig.Export(content, file, parser.overwrite, complete = layer.hasRules)
    }

    private val ALIASES = mapOf(
        "-h" to "--help", "-b" to "--branch", "-o" to "--output", "-n" to "--dry-run", "-v" to "--verbose",
    )

    private class Parser(private val args: List<String>, private val exportCommand: Boolean) {
        val settings = ConfigMerger()

        var exportFormat: ConfigExporter.Format? = null
        var exportFile: Path? = null
        var overwrite = false

        private var index = 0

        /** Value given as `--option=value`, consumed by the next [value] call. */
        private var inlineValue: String? = null

        /** Index of the rule the command line added last, which `--if-*` and `--name` refer to; reset by `--config`. */
        private var currentRule: Int? = null
        private val currentRuleSettings = mutableSetOf<String>()

        /** Returns false when help was asked for. */
        fun parse(): Boolean {
            var positionalOnly = false
            while (index < args.size) {
                val raw = args[index++]
                if (positionalOnly || raw == "-" || !raw.startsWith("-")) {
                    settings.commandLine(Setting.REPOSITORY, raw, kind = "repository") { copy(repository = raw) }
                    continue
                }
                if (raw == "--") {
                    positionalOnly = true
                    continue
                }

                val typed = splitInlineValue(raw)
                when (val option = ALIASES[typed] ?: typed) {
                    "--help" -> return false

                    "--config" -> config(value(typed))

                    // input
                    "--branch" -> {
                        val name = parse(typed, Values::branch)
                        settings.commandLine(Setting.INPUT, typed, option, repeatable = true) { owned ->
                            val names = (input as? RewriteInput.Selection.Branches)?.names.takeIf { owned }.orEmpty()
                            if (name in names) throw ConfigParseException("branch '$name' is given twice")
                            copy(input = RewriteInput.Selection.Branches(names + name))
                        }
                    }

                    "--up-to" -> {
                        val revision = parse(typed, Values::revision)
                        settings.commandLine(Setting.INPUT, typed, option) { copy(input = RewriteInput.Selection.UpTo(revision)) }
                    }

                    // scope
                    "--range" -> parse(typed, Values::range).let { settings.commandLine(Setting.RANGE, typed) { _ -> copy(range = it) } }
                    "--since" -> parse(typed, Values::time).let { settings.commandLine(Setting.SINCE, typed) { _ -> copy(since = it) } }
                    "--until" -> parse(typed, Values::time).let { settings.commandLine(Setting.UNTIL, typed) { _ -> copy(until = it) } }
                    "--match" -> parse(typed, Values::match).let { settings.commandLine(Setting.MATCH, typed) { _ -> copy(match = it) } }
                    "--author", "--committer", "--message", "--path", "--hash" -> {
                        val matcher = condition(option.removePrefix("--"), typed)
                        settings.commandLine(Setting.CONDITIONS, typed, kind = "condition", repeatable = true) { owned ->
                            copy(conditions = conditions.takeIf { owned }.orEmpty() + matcher)
                        }
                    }

                    // rules
                    "--set-author" -> addRule(typed, RewriteAction.SetAuthor(parse(typed, Values::ident)))
                    "--set-committer" -> addRule(typed, RewriteAction.SetCommitter(parse(typed, Values::ident)))
                    "--remove-path" -> addRule(typed, RewriteAction.RemovePath(parse(typed, Values::glob)))
                    "--drop" -> addRule(typed, RewriteAction.Drop)
                    "--mailmap" -> addRule(typed, parse(typed) { Values.mailmap(Path(Values.text(it, "the mailmap file")))})
                    "--replace-message" -> {
                        val regex = parse(typed, Values::regex)
                        val replacement = parse(typed) { Values.replacement(regex, it) }
                        addRule(typed, RewriteAction.ReplaceMessage(regex, replacement))
                    }

                    // rule settings
                    "--if-author", "--if-committer", "--if-message", "--if-path", "--if-hash" -> {
                        val matcher = condition(option.removePrefix("--if-"), typed)
                        editRule(typed, repeatable = true) { copy(conditions = conditions + matcher) }
                    }

                    "--if-match" -> {
                        val mode = parse(typed, Values::match)
                        editRule(typed) { copy(match = mode) }
                    }

                    "--name" -> {
                        val name = parse(typed) { Values.text(it, "a rule name") }
                        val taken = settings.merged.rules.orEmpty().withIndex().find { [i, rule] -> i != currentRule && rule.name == name }
                        if (taken != null) throw ConfigParseException("rule name '$name' is already used by rule ${taken.index + 1}")
                        editRule(typed) { copy(name = name) }
                    }

                    // output
                    "--in-place" -> settings.commandLine(Setting.OUTPUT, typed) { copy(output = RewriteOutput.InPlace) }
                    "--to-branch" -> parse(typed, Values::branch).let {
                        settings.commandLine(Setting.OUTPUT, typed) { _ -> copy(output = RewriteOutput.Branch(it)) }
                    }

                    "--output" -> parse(typed) { Path(Values.text(it, "the output path")) }.let {
                        settings.commandLine(Setting.OUTPUT, typed) { _ -> copy(output = RewriteOutput.Repository(it)) }
                    }

                    // options
                    "--dry-run", "--no-dry-run" -> settings.commandLine(Setting.DRY_RUN, typed) { copy(dryRun = option == "--dry-run") }
                    "--verbose", "--no-verbose" -> settings.commandLine(Setting.VERBOSE, typed) { copy(verbose = option == "--verbose") }
                    "--backup", "--no-backup" -> settings.commandLine(Setting.BACKUP, typed) { copy(backup = option == "--backup") }

                    // export
                    "--export-format", "--export-file", "--force" -> {
                        if (!exportCommand) throw ConfigParseException("'$typed' only works with the export command")
                        when (option) {
                            "--export-format" -> exportFormat = once(typed, exportFormat) { parse(typed, ConfigExporter.Format::parse) }
                            "--export-file" -> exportFile = once(typed, exportFile) { parse(typed) { Path(Values.text(it, "the export file")) } }
                            else -> overwrite = once(typed, true.takeIf { overwrite }) { true }
                        }
                    }

                    "--log-level" -> settings.commandLine(Setting.LOG_LEVEL, typed) { copy(logLevel = parse(typed, LogLevel::parse)) }
                    "--log-file" -> settings.commandLine(Setting.LOG_FILE, typed) { copy(logFile = parse(typed) { Path(Values.text(it, "the log file")) }) }
                    "--no-log-file" -> settings.commandLine(Setting.LOG_FILE, typed) { copy(logFile = NoOpPath) }
                    "--remove-empty-commits", "--no-remove-empty-commits" ->
                        settings.commandLine(Setting.REMOVE_EMPTY_COMMITS, typed) { copy(removeEmptyCommits = option == "--remove-empty-commits") }
                    "--commit-map" -> settings.commandLine(Setting.COMMIT_MAP, typed) { copy(commitMap = parse(typed) { Path(Values.text(it, "the commit map file")) }) }

                    else -> throw ConfigParseException("unknown option '$typed'")
                }
                if (inlineValue != null) throw ConfigParseException("option '$typed' takes no value")
            }
            return true
        }

        private fun config(file: String) {
            val path = Path(file)
            settings.merge(readConfig(path), ConfigSource.File(path))
            // rule settings after a config file must not silently attach to a rule given before it
            currentRule = null
        }

        private fun addRule(option: String, action: RewriteAction) {
            settings.commandLine(Setting.RULES, option, kind = "rule", repeatable = true) { owned ->
                copy(rules = rules.takeIf { owned }.orEmpty() + RuleSpec(action))
            }
            currentRule = settings.merged.rules!!.lastIndex
            currentRuleSettings.clear()
        }

        private fun editRule(option: String, repeatable: Boolean = false, change: RuleSpec.() -> RuleSpec) {
            val index = currentRule ?: throw ConfigParseException(
                "'$option' must follow a rule given on the command line, e.g. --drop $option ... " +
                    "(a --config in between ends the rule)"
            )
            if (!repeatable && !currentRuleSettings.add(option)) throw ConfigParseException("'$option' may be given only once per rule")
            settings.amend {
                copy(rules = rules!!.toMutableList().also { it[index] = it[index].change() })
            }
        }

        private fun condition(field: String, option: String): CommitMatcher {
            val kind = requireNotNull(ConditionField.byId(field)) { "unknown condition field '$field'" }
            return parse(option, kind::matcher)
        }

        private fun splitInlineValue(raw: String): String {
            val eq = raw.indexOf('=')
            if (!raw.startsWith("--") || eq == -1) return raw
            inlineValue = raw.substring(eq + 1)
            return raw.substring(0, eq)
        }

        private fun value(option: String): String {
            inlineValue?.let {
                inlineValue = null
                return it
            }
            if (index >= args.size) throw ConfigParseException("option '$option' needs a value")
            return args[index++]
        }

        /** Reads the next value of [option] and checks it with [check], which throws [IllegalArgumentException]. */
        private inline fun <T> parse(option: String, check: (String) -> T): T {
            val value = value(option)
            return try {
                check(value)
            } catch (e: IllegalArgumentException) {
                throw ConfigParseException("invalid value for '$option': ${e.message}", e)
            }
        }

        private inline fun <T : Any> once(option: String, current: T?, read: () -> T): T {
            if (current != null) throw ConfigParseException("'$option' may be given only once")
            return read()
        }
    }
}
