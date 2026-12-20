package com.fantamomo.git.rewriter.engine

import com.fantamomo.git.rewriter.model.*
import com.fantamomo.git.rewriter.util.StringReader
import org.snakeyaml.engine.v2.api.Load
import org.snakeyaml.engine.v2.api.LoadSettings
import java.nio.file.Path
import java.time.*
import java.util.regex.PatternSyntaxException
import kotlin.io.path.*

// turns command-line arguments into a [ParsedConfig]
object ConfigParseEngine {

    // the "how to use" message
    const val USAGE = """
        Usage: git-rewriter [options] [<repository>]

        Input → Scope → Rules → Output.
        <repository> defaults to the current directory.
        Arguments of the form @file are replaced by the arguments in that file.

        Input (default: every branch and tag):
          -b, --branch <name>          read only this branch (repeatable)
              --up-to <rev>            read every commit up to <rev>

        Scope (default: every commit of the input):
              --range <from>..<to>     commits after <from> up to <to>; either end may be empty
              --since <date>           committed at or after <date>
              --until <date>           committed at or before <date>
              --author <regex>         author name or e-mail matches
              --committer <regex>      committer name or e-mail matches
              --message <regex>        commit message matches
              --path <glob>            commit changes a matching path
              --hash <prefix>          commit id starts with <prefix>
              --match <mode>           combine the matchers above: all (default), any,
                                       at-least:N, at-most:N, exactly:N
          <date> is 2026-01-31, 2026-01-31T12:00 or 2026-01-31T12:00:00Z.

        Rules (at least one; applied in order):
              --set-author "N <e>"     replace author
              --set-committer "N <e>"  replace committer
              --replace-message <regex> <replacement>
              --remove-path <glob>     remove files from the tree
              --drop                   remove the commit

        Rule conditions (apply to the rule just before them; checked against the
        original commit, so earlier rules do not affect later conditions):
              --if-author <regex>      --if-committer <regex>   --if-message <regex>
              --if-path <glob>         --if-hash <prefix>
              --if-match <mode>        combine this rule's conditions, like --match

        Example: --set-author "X <x@new>" --if-author a@old --set-author "Y <y@new>" --if-author b@old

        Output (default: --in-place):
              --in-place               move the input's refs
              --to-branch <name>       write the result to a new branch
          -o, --output <dir>           write the result into a new repository

        Options:
          -n, --dry-run                change nothing, only report
          -v, --verbose                report every rewritten commit
              --no-backup              do not keep refs/original/*
          -h, --help                   show this help
    """.trimIndent()

    fun parse(args: Array<String>): ParsedConfig = Parser(expandArgumentFiles(args.asList())).parse()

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

    private class Parser(private val args: List<String>) {
        private var index = 0

        /** Value given as `--option=value`, consumed by the next [value] call. */
        private var inlineValue: String? = null

        // input
        private var repository: Path? = null
        private val branches = mutableListOf<String>()
        private var upTo: String? = null

        // scope
        private var range: RewriteScope.CommitRange? = null
        private var since: Instant? = null
        private var until: Instant? = null
        private val matchers = mutableListOf<CommitMatcher>()
        private var matchMode = "all"

        // rules
        private class RuleBuilder(val action: RewriteAction) {
            val conditions = mutableListOf<CommitMatcher>()
            var matchMode = "all"
        }

        private val rules = mutableListOf<RuleBuilder>()

        // output
        private var output: RewriteOutput? = null

        private var options = RewriteOptions.DEFAULT

        fun parse(): ParsedConfig {
            var positionalOnly = false
            while (index < args.size) {
                val raw = args[index++]
                if (positionalOnly || raw == "-" || !raw.startsWith("-")) {
                    setRepository(raw)
                    continue
                }
                if (raw == "--") {
                    positionalOnly = true
                    continue
                }

                val option = splitInlineValue(raw)
                when (option) {
                    "-h", "--help" -> return ParsedConfig.Help

                    // config
                    "--config" -> readConfigFile(value(option))

                    // input
                    "-b", "--branch" -> branches += value(option)
                    "--up-to" -> upTo = once(option, upTo) { value(option) }

                    // scope
                    "--range" -> range = once(option, range) { commitRange(option) }
                    "--since" -> since = once(option, since) { time(option) }
                    "--until" -> until = once(option, until) { time(option) }
                    "--author", "--committer", "--message", "--path", "--hash" ->
                        matchers += matcher(option.removePrefix("--"), option)
                    "--match" -> matchMode = matchMode(option)

                    // rules
                    "--set-author" -> rules += RuleBuilder(RewriteAction.SetAuthor(ident(option)))
                    "--set-committer" -> rules += RuleBuilder(RewriteAction.SetCommitter(ident(option)))
                    "--replace-message" -> rules += RuleBuilder(RewriteAction.ReplaceMessage(regex(option), value(option)))
                    "--remove-path" -> rules += RuleBuilder(RewriteAction.RemovePath(value(option)))
                    "--drop" -> rules += RuleBuilder(RewriteAction.Drop)

                    // rule conditions
                    "--if-author", "--if-committer", "--if-message", "--if-path", "--if-hash" ->
                        lastRule(option).conditions += matcher(option.removePrefix("--if-"), option)
                    "--if-match" -> lastRule(option).matchMode = matchMode(option)

                    // output
                    "--in-place" -> setOutput(RewriteOutput.InPlace)
                    "--to-branch" -> setOutput(RewriteOutput.Branch(value(option)))
                    "-o", "--output" -> setOutput(RewriteOutput.Repository(Path(value(option))))

                    // options
                    "-n", "--dry-run" -> options = options.copy(dryRun = true)
                    "-v", "--verbose" -> options = options.copy(verbose = true)
                    "--no-backup" -> options = options.copy(backup = false)

                    else -> throw ConfigParseException("unknown option '$option'")
                }
                if (inlineValue != null) throw ConfigParseException("option '$option' takes no value")
            }

            if (rules.isEmpty()) throw ConfigParseException("nothing to do: give at least one rule (see --help)")

            return ParsedConfig.Run(
                RewritePlan(
                    input = buildInput(),
                    scope = buildScope(),
                    rules = rules.mapIndexed { i, rule ->
                        RewriteRule(rule.action, groupMatcher(rule.conditions, rule.matchMode, "--if-match", "rule ${i + 1}"))
                    },
                    output = output ?: RewriteOutput.InPlace,
                    options = options,
                )
            )
        }

        private fun readConfigFile(file: String) {
            val path = Path(file)
            if (path.notExists()) throw ConfigParseException("config file not found: $file")
            if (path.isDirectory()) throw ConfigParseException("config file is a directory: $file")
            val maxSize = 2719
            // yep, the number was pulled out of thin air
            if (path.fileSize() >= maxSize) throw ConfigParseException("config file is too large: $file (max $maxSize bytes)")
            val loader = Load(LoadSettings.builder().build())
            val yamlConfig = loader.loadFromReader(path.reader()) ?: throw ConfigParseException("config file is empty: $file")
            println("file: $file, content: $yamlConfig")
            if (yamlConfig !is Map<*, *>) throw ConfigParseException("config file is not a map: $file")


            (yamlConfig["repository"] as? String)?.let { Path(it) }?.let { repository = it }
            when (val branches = (yamlConfig["input"] as? Map<*, *>)?.get("branches")) {
                is String -> this.branches.addAll(branches.split(';'))
                is List<*> -> this.branches.addAll(branches.filterIsInstance<String>())
            }
            val scopes = yamlConfig["scope"] as? Map<*, *>
            if (scopes != null) {
                val range = scopes["range"] as? Map<*, *>
                if (range != null) {
                    val from = range["from"] as? String
                    val to = range["to"] as? String
                    if (from != null || to != null) {
                        this.range = RewriteScope.CommitRange(from, to)
                    }
                }
                (scopes["since"] as? String)?.let { since = time(it) }
                (scopes["until"] as? String)?.let { until = time(it) }
                // TODO: read conditions
            }
            val rules = yamlConfig["rules"] as? List<*>
            if (rules != null) {
                for (rule in rules) {
                    if (rule !is Map<*, *>) continue
                    val name = rule["name"] as? String ?: continue
                    val ifCondition = rule["if"] as? Map<*, *> ?: continue
                    // TODO: read conditions
                    val action = rule["action"] as? Map<*, *> ?: continue
                    val actionType = action["type"] as? String ?: continue
                    val actionValue = action["value"] as? String ?: continue
                    // TODO: add rule
                }
            }
            val output = yamlConfig["output"] as? Map<*, *>
            if (output != null) {
                val type = output["type"] as? String
                when (type) {
                    "repository" -> {
                        val path = output["path"] as? String ?: throw ConfigParseException("output path is required")
                        setOutput(RewriteOutput.Repository(Path(path)))
                    }
                    "in-place" -> setOutput(RewriteOutput.InPlace)
                    "branch" -> {
                        val name = output["branch"] as? String ?: throw ConfigParseException("branch name is required")
                        setOutput(RewriteOutput.Branch(name))
                    }
                }
            }
        }

        private fun buildInput(): RewriteInput {
            if (branches.isNotEmpty() && upTo != null) {
                throw ConfigParseException("--branch and --up-to cannot be combined")
            }
            val selection = when {
                branches.isNotEmpty() -> RewriteInput.Selection.Branches(branches.distinct())
                upTo != null -> RewriteInput.Selection.UpTo(upTo!!)
                else -> RewriteInput.Selection.AllRefs
            }
            return RewriteInput(repository ?: Path("."), selection)
        }

        private fun buildScope(): RewriteScope {
            val time = if (since == null && until == null) null else try {
                RewriteScope.TimeRange(since, until)
            } catch (e: IllegalArgumentException) {
                throw ConfigParseException("invalid time range: ${e.message}", e)
            }
            return RewriteScope(range, time, groupMatcher(matchers, matchMode, "--match", "scope"))
        }

        // combines [matchers] according to [mode]; [option] and [owner] are only used in error messages
        private fun groupMatcher(
            matchers: List<CommitMatcher>,
            mode: String,
            option: String,
            owner: String,
        ): GroupMatcher<CommitMatcher> {
            val list = matchers.toList()
            if (list.isEmpty()) return GroupMatcher.Any

            val name = mode.substringBefore(':')
            val count by lazy {
                mode.substringAfter(':', "").toIntOrNull()
                    ?: throw ConfigParseException("$option $name needs a count, e.g. $name:2 ($owner)")
            }
            return try {
                when (name) {
                    "all" -> GroupMatcher.AllOf(list)
                    "any" -> GroupMatcher.AnyOf(list)
                    "at-least" -> GroupMatcher.AtLeast(list, count)
                    "at-most" -> GroupMatcher.AtMost(list, count)
                    "exactly" -> GroupMatcher.Exactly(list, count)
                    else -> throw ConfigParseException("unknown $option mode '$mode' ($owner)")
                }
            } catch (e: IllegalArgumentException) {
                throw ConfigParseException("invalid $option '$mode' ($owner): ${e.message}", e)
            }
        }

        private fun lastRule(option: String): RuleBuilder =
            rules.lastOrNull() ?: throw ConfigParseException("'$option' must follow a rule, e.g. --drop $option ...")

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

        // reads the value of a matcher option; [kind] is author, committer, message, path or hash
        private fun matcher(kind: String, option: String): CommitMatcher = when (kind) {
            "author" -> CommitMatcher.Author(regex(option))
            "committer" -> CommitMatcher.Committer(regex(option))
            "message" -> CommitMatcher.Message(regex(option))
            "path" -> CommitMatcher.Path(value(option))
            "hash" -> CommitMatcher.Hash(value(option))
            else -> error("unknown matcher kind '$kind'")
        }

        @Suppress("PrivatePropertyName")
        private val MATCH_MODE = Regex("all|any|(at-least|at-most|exactly):\\d+")

        private fun matchMode(option: String): String {
            val mode = value(option)
            if (!MATCH_MODE.matches(mode)) {
                throw ConfigParseException("invalid $option '$mode': use all, any, at-least:N, at-most:N or exactly:N")
            }
            return mode
        }

        private fun regex(option: String): Regex {
            val pattern = value(option)
            return try {
                Regex(pattern)
            } catch (e: PatternSyntaxException) {
                throw ConfigParseException("invalid regex for '$option': ${e.description}", e)
            }
        }

        private fun ident(option: String): PersonIdent = try {
            PersonIdent.parse(value(option))
        } catch (e: IllegalArgumentException) {
            throw ConfigParseException("invalid value for '$option': ${e.message}", e)
        }

        private fun commitRange(option: String): RewriteScope.CommitRange {
            val text = value(option)
            if (!text.contains("..")) throw ConfigParseException("'$option' expects <from>..<to>, got '$text'")
            val from = text.substringBefore("..").ifEmpty { null }
            val to = text.substringAfter("..").ifEmpty { null }
            if (from == null && to == null) throw ConfigParseException("'$option' needs at least one end")
            return RewriteScope.CommitRange(from, to)
        }

        private fun time(option: String): Instant {
            val text = value(option)
            val zone = ZoneId.systemDefault()
            return runCatching { Instant.parse(text) }.getOrNull()
                ?: runCatching { OffsetDateTime.parse(text).toInstant() }.getOrNull()
                ?: runCatching { LocalDateTime.parse(text).atZone(zone).toInstant() }.getOrNull()
                ?: runCatching { LocalDate.parse(text).atStartOfDay(zone).toInstant() }.getOrNull()
                ?: throw ConfigParseException("invalid date for '$option': '$text'")
        }

        private inline fun <T : Any> once(option: String, current: T?, read: () -> T): T {
//            if (current != null) throw ConfigParseException("'$option' may be given only once") // TODO: get the check back to work (suspended because of yaml file)
            return read()
        }

        private fun setRepository(path: String) {
//            if (repository != null) throw ConfigParseException("more than one repository given") // TODO: get the check back to work (suspended because of yaml file)
            repository = Path(path)
        }

        private fun setOutput(value: RewriteOutput) {
//            if (output != null) throw ConfigParseException("only one of --in-place / --to-branch / --output may be given") // TODO: get the check back to work (suspended because of yaml file)
            output = value
        }
    }
}
