package com.fantamomo.git.rewriter.engine.config

import com.fantamomo.git.rewriter.model.*
import kotlin.io.path.Path

class ConfigMerger {
    var merged = ConfigLayer()
        private set

    private val owners = mutableMapOf<Setting, ConfigSource>()

    private val given = mutableMapOf<Setting, Given>()

    private class Given(val kind: String, val option: String)

    fun sourceOf(setting: Setting): ConfigSource? = owners[setting]

    fun merge(layer: ConfigLayer, source: ConfigSource.File) {
        merged = merged.copy(
            repository = layer.repository ?: merged.repository,
            input = layer.input ?: merged.input,
            range = layer.range ?: merged.range,
            since = layer.since ?: merged.since,
            until = layer.until ?: merged.until,
            conditions = layer.conditions ?: merged.conditions,
            match = layer.match ?: merged.match,
            rules = layer.rules ?: merged.rules,
            output = layer.output ?: merged.output,
            dryRun = layer.dryRun ?: merged.dryRun,
            verbose = layer.verbose ?: merged.verbose,
            backup = layer.backup ?: merged.backup,
            logLevel = layer.logLevel ?: merged.logLevel,
            logFile = layer.logFile ?: merged.logFile,
            removeEmptyCommits = layer.removeEmptyCommits ?: merged.removeEmptyCommits,
            commitMap = layer.commitMap ?: merged.commitMap
        )
        for (setting in layer.settings) owners[setting] = source
    }

    fun commandLine(
        setting: Setting,
        option: String,
        kind: String = option,
        repeatable: Boolean = false,
        change: ConfigLayer.(owned: Boolean) -> ConfigLayer,
    ) {
        val previous = given[setting]
        if (previous != null) {
            if (previous.kind != kind) throw ConfigParseException(
                "'$option' conflicts with '${previous.option}': the command line may give only one ${setting.description}"
            )
            if (!repeatable) throw ConfigParseException("'$option' may be given only once on the command line")
        } else {
            given[setting] = Given(kind, option)
        }
        val owned = owners[setting] == ConfigSource.CommandLine
        merged = merged.change(owned)
        owners[setting] = ConfigSource.CommandLine
    }

    fun amend(change: ConfigLayer.() -> ConfigLayer) {
        merged = merged.change()
    }

    fun toPlan(): RewritePlan {
        val rules = buildRules()
        if (rules.isEmpty()) throw ConfigParseException("nothing to do: give at least one rule (see --help)")
        return RewritePlan(buildInput(), buildScope(), rules, buildOutput(), buildOptions())
    }

    fun checkPartial() {
        buildInput()
        buildScope()
        buildRules()
    }

    private fun buildInput() = RewriteInput(Path(merged.repository ?: "."), merged.input ?: RewriteInput.Selection.AllRefs)

    private fun buildScope(): RewriteScope {
        val [since, until] = merged.since to merged.until
        if (since != null && until != null && since.instant.isAfter(until.instant)) throw ConfigParseException(
            "the time range is empty: since '${since.text}' (from ${owners[Setting.SINCE]}) " +
                "is after until '${until.text}' (from ${owners[Setting.UNTIL]})"
        )
        val time = if (since == null && until == null) null else RewriteScope.TimeRange(since?.instant, until?.instant)
        val match = merged.match ?: MatchMode.ALL
        val matcher = try {
            match.group(merged.conditions.orEmpty())
        } catch (e: IllegalArgumentException) {
            throw ConfigParseException("scope: ${e.message} (match from ${owners[Setting.MATCH]}, conditions from ${owners[Setting.CONDITIONS]})", e)
        }
        return RewriteScope(merged.range, time, matcher)
    }

    private fun buildRules(): List<RewriteRule> = merged.rules.orEmpty().mapIndexed { i, rule ->
        val condition = try {
            (rule.match ?: MatchMode.ALL).group(rule.conditions)
        } catch (e: IllegalArgumentException) {
            throw ConfigParseException("${rule.label(i)}: ${e.message}", e)
        }
        RewriteRule(rule.name, rule.action, condition)
    }

    private fun buildOutput() = merged.output ?: RewriteOutput.InPlace

    private fun buildOptions() = RewriteOptions(
        dryRun = merged.dryRun ?: RewriteOptions.DEFAULT.dryRun,
        verbose = merged.verbose ?: RewriteOptions.DEFAULT.verbose,
        backup = merged.backup ?: RewriteOptions.DEFAULT.backup,
        logLevel = merged.logLevel ?: RewriteOptions.DEFAULT.logLevel,
        logFile = merged.logFile ?: RewriteOptions.DEFAULT.logFile,
        removeEmptyCommits = merged.removeEmptyCommits ?: RewriteOptions.DEFAULT.removeEmptyCommits,
        commitMap = merged.commitMap ?: RewriteOptions.DEFAULT.commitMap,
    )
}