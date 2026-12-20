package com.fantamomo.git.rewriter.engine.config

import com.fantamomo.git.rewriter.model.CommitMatcher
import com.fantamomo.git.rewriter.model.RewriteAction
import com.fantamomo.git.rewriter.model.RewriteInput
import com.fantamomo.git.rewriter.model.RewriteOutput
import com.fantamomo.git.rewriter.util.NoOpPath
import org.snakeyaml.engine.v2.api.Dump
import org.snakeyaml.engine.v2.api.DumpSettings
import org.snakeyaml.engine.v2.common.FlowStyle
import org.snakeyaml.engine.v2.schema.CoreSchema

object ConfigExporter {
    enum class Format(val id: String) {
        YAML("yaml"), ARGS("args");

        companion object {
            fun parse(id: String): Format = entries.find { it.id == id }
                ?: throw IllegalArgumentException("unknown export format '$id': use yaml or args")
        }
    }

    private val dump = Dump(
        DumpSettings.builder()
            .setSchema(CoreSchema())
            .setDefaultFlowStyle(FlowStyle.BLOCK)
            .setIndent(2)
            .setIndicatorIndent(2)
            .setIndentWithIndicator(true)
            .setSplitLines(false)
            .build()
    )

    fun toYaml(layer: ConfigLayer): String {
        val root = linkedMapOf<String, Any>("version" to YamlConfigReader.VERSION)
        layer.repository?.let { root["repository"] = it }
        when (val input = layer.input) {
            is RewriteInput.Selection.Branches -> root["input"] = mapOf("branches" to input.names)
            is RewriteInput.Selection.UpTo -> root["input"] = mapOf("up-to" to input.revision)
            RewriteInput.Selection.AllRefs, null -> {}
        }

        val scope = linkedMapOf<String, Any>()
        layer.range?.let { range ->
            scope["range"] = buildMap { range.from?.let { put("from", it) }; range.to?.let { put("to", it) } }
        }
        layer.since?.let { scope["since"] = it.text }
        layer.until?.let { scope["until"] = it.text }
        layer.match?.let { scope["match"] = it.toString() }
        layer.conditions?.let { scope["conditions"] = it.map(::yamlCondition) }
        if (scope.isNotEmpty()) root["scope"] = scope

        layer.rules?.let { rules -> root["rules"] = rules.mapIndexed(::yamlRule) }

        when (val output = layer.output) {
            RewriteOutput.InPlace -> root["output"] = mapOf("type" to "in-place")
            is RewriteOutput.Branch -> root["output"] = mapOf("type" to "branch", "name" to output.name)
            is RewriteOutput.Repository -> root["output"] = mapOf("type" to "repository", "path" to output.path.toString())
            null -> {}
        }

        val options = linkedMapOf<String, Any>()
        layer.dryRun?.let { options["dry-run"] = it }
        layer.verbose?.let { options["verbose"] = it }
        layer.backup?.let { options["backup"] = it }
        layer.logLevel?.let { options["log-level"] = it.name.lowercase() }
        layer.logFile?.let { options["log-file"] = if (it == NoOpPath) false else it.toString() }
        layer.removeEmptyCommits?.let { options["remove-empty-commits"] = it }
        layer.commitMap?.let { options["commit-map"] = it.toString() }
        if (options.isNotEmpty()) root["options"] = options

        return "# git-rewriter configuration\n" + dump.dumpToString(root)
    }

    private fun yamlCondition(matcher: CommitMatcher): Map<String, String> {
        val [field, pattern] = condition(matcher)
        return linkedMapOf("field" to field.id, field.key to pattern)
    }

    private fun yamlRule(index: Int, rule: RuleSpec): Map<String, Any> = buildMap {
        rule.name?.let { put("name", it) }
        if (rule.conditions.isNotEmpty()) put("if", buildMap {
            rule.match?.let { put("match", it.toString()) }
            put("conditions", rule.conditions.map(::yamlCondition))
        })
        put("action", when (val action = rule.action) {
            is RewriteAction.SetAuthor -> mapOf("type" to ActionType.SET_AUTHOR.id, "value" to action.ident.toString())
            is RewriteAction.SetCommitter -> mapOf("type" to ActionType.SET_COMMITTER.id, "value" to action.ident.toString())
            is RewriteAction.ReplaceMessage -> mapOf(
                "type" to ActionType.REPLACE_MESSAGE.id, "regex" to action.pattern.pattern, "replacement" to action.replacement,
            )
            is RewriteAction.RemovePath -> mapOf("type" to ActionType.REMOVE_PATH.id, "glob" to action.glob)
            is RewriteAction.ApplyMailmap -> mapOf("type" to ActionType.MAILMAP.id, "file" to action.file.toString())
            RewriteAction.Drop -> mapOf("type" to ActionType.DROP.id)
            else -> throw ConfigParseException("${rule.label(index)} has an action that only exists in code and cannot be exported")
        })
    }

    private fun condition(matcher: CommitMatcher) = ConditionField.of(matcher)
        ?: throw ConfigParseException("a condition that only exists in code cannot be exported")

    fun toArgs(layer: ConfigLayer): List<List<String>> = buildList {
        fun option(name: String, vararg values: String) {
            if (values.drop(1).any { it.startsWith("@") }) throw ConfigParseException(
                "'$name ${values.joinToString(" ")}' cannot be written as arguments: a value starts with '@'; export to YAML instead"
            )
            val first = values.firstOrNull()
            add(if (first?.startsWith("@") == true) listOf("$name=$first") + values.drop(1) else listOf(name, *values))
        }

        when (val input = layer.input) {
            is RewriteInput.Selection.Branches -> input.names.forEach { option("--branch", it) }
            is RewriteInput.Selection.UpTo -> option("--up-to", input.revision)
            RewriteInput.Selection.AllRefs, null -> {}
        }
        layer.range?.let { option("--range", "${it.from.orEmpty()}..${it.to.orEmpty()}") }
        layer.since?.let { option("--since", it.text) }
        layer.until?.let { option("--until", it.text) }
        layer.conditions?.forEach { val [field, pattern] = condition(it); option("--${field.id}", pattern) }
        layer.match?.let { option("--match", it.toString()) }

        layer.rules?.forEachIndexed { i, rule ->
            when (val action = rule.action) {
                is RewriteAction.SetAuthor -> option("--set-author", action.ident.toString())
                is RewriteAction.SetCommitter -> option("--set-committer", action.ident.toString())
                is RewriteAction.ReplaceMessage -> option("--replace-message", action.pattern.pattern, action.replacement)
                is RewriteAction.RemovePath -> option("--remove-path", action.glob)
                RewriteAction.Drop -> option("--drop")
                else -> throw ConfigParseException("${rule.label(i)} has an action that only exists in code and cannot be exported")
            }
            rule.name?.let { option("--name", it) }
            rule.conditions.forEach { val [field, pattern] = condition(it); option("--if-${field.id}", pattern) }
            rule.match?.let { option("--if-match", it.toString()) }
        }

        when (val output = layer.output) {
            RewriteOutput.InPlace -> option("--in-place")
            is RewriteOutput.Branch -> option("--to-branch", output.name)
            is RewriteOutput.Repository -> option("--output", output.path.toString())
            null -> {}
        }
        layer.dryRun?.let { option(if (it) "--dry-run" else "--no-dry-run") }
        layer.verbose?.let { option(if (it) "--verbose" else "--no-verbose") }
        layer.backup?.let { option(if (it) "--backup" else "--no-backup") }
        layer.logLevel?.let { option("--log-level", it.name.lowercase()) }
        layer.logFile?.let { if (it == NoOpPath) option("--no-log-file") else option("--log-file", it.toString()) }

        layer.repository?.let { repository ->
            if (repository.startsWith("@")) throw ConfigParseException(
                "the repository '$repository' starts with '@' and cannot be written as an argument; export to YAML instead"
            )
            // '--' keeps a repository that looks like an option positional
            add(if (repository.startsWith("-")) listOf("--", repository) else listOf(repository))
        }
    }

    fun toCommandLine(layer: ConfigLayer): String = toArgs(layer).flatten().joinToString(" ", transform = ::quote)

    fun toArgumentFile(layer: ConfigLayer): String =
        toArgs(layer).joinToString("\n", postfix = "\n") { group -> group.joinToString(" ", transform = ::quote) }

    private val PLAIN = Regex("[A-Za-z0-9_./:,+-][A-Za-z0-9_./:,+=@-]*")

    fun quote(arg: String): String = when {
        PLAIN.matches(arg) -> arg
        '\\' !in arg && '\'' !in arg -> "'$arg'"
        else -> buildString {
            append('"')
            for (c in arg) {
                if (c in "\\\"$`") append('\\')
                append(c)
            }
            append('"')
        }
    }
}
