package com.fantamomo.git.rewriter.engine.config

import com.fantamomo.git.rewriter.model.*
import com.fantamomo.git.rewriter.model.RewriteAction.ReplaceMessage
import com.fantamomo.git.rewriter.util.NoOpPath
import org.snakeyaml.engine.v2.api.LoadSettings
import org.snakeyaml.engine.v2.api.lowlevel.Compose
import org.snakeyaml.engine.v2.exceptions.MarkedYamlEngineException
import org.snakeyaml.engine.v2.exceptions.YamlEngineException
import org.snakeyaml.engine.v2.nodes.*
import org.snakeyaml.engine.v2.schema.CoreSchema
import java.io.IOException
import java.nio.file.Path
import kotlin.io.path.*

/**
 * Reads a config file strictly: unknown keys, wrong types, invalid values and contradictions are all
 * rejected, and every problem in the file is reported at once with its line, not only the first.
 *
 * ```yaml
 * version: 1                      # required
 * repository: path/to/repo
 * input:                          # either branches or up-to
 *   branches: [main, develop]
 *   up-to: v1.0
 * scope:
 *   range: { from: abc123, to: HEAD }   # or "abc123..HEAD"
 *   since: "2025-01-01"
 *   until: "2026-12-31"
 *   match: all                    # all, any, none, at-least:N, at-most:N, exactly:N
 *   conditions:
 *     - { field: author, regex: '@example\.com' }    # author, committer, message: regex
 *     - { field: path, glob: '*.log' }              # path: glob, hash: prefix
 * rules:
 *   - name: rename                # optional
 *     if: { match: any, conditions: [...] }         # optional
 *     action: { type: set-author, value: "Name <mail>" }
 * output: { type: branch, name: clean }  # in-place | branch (name) | repository (path)
 * options:
 *   dry-run: true
 *   verbose: false
 *   backup: true
 *   log-level: info
 *   log-file: git-rewrite.log
 *   remove-empty-commits: true
 *   commit-map: commit-map.yaml
 * ```
 */
// [baseDir]: the directory that relative paths in the file are resolved against, or null to keep them as written
internal class YamlConfigReader private constructor(private val baseDir: Path?) {
    private val issues = mutableListOf<ConfigIssue>()

    companion object {
        const val VERSION = 1
        const val MAX_SIZE = 1L shl 20

        private val ROOT_KEYS = listOf("version", "repository", "input", "scope", "rules", "output", "options")
        private val INPUT_KEYS = listOf("branches", "up-to")
        private val SCOPE_KEYS = listOf("range", "since", "until", "match", "conditions")
        private val RANGE_KEYS = listOf("from", "to")
        private val RULE_KEYS = listOf("name", "if", "action")
        private val GROUP_KEYS = listOf("match", "conditions")
        private val OUTPUT_KEYS = listOf("type", "name", "path")
        private val OPTION_KEYS = listOf("dry-run", "verbose", "backup", "log-level", "log-file", "remove-empty-commits", "commit-map")
        private val OUTPUT_TYPES = mapOf("in-place" to emptyList(), "branch" to listOf("name"), "repository" to listOf("path"))

        private val settings: LoadSettings = LoadSettings.builder()
            .setSchema(CoreSchema())
            .setMaxAliasesForCollections(20)
            .setAllowRecursiveKeys(false)
            .setCodePointLimit(MAX_SIZE.toInt())
            .build()

        fun read(file: Path): ConfigLayer {
            val name = file.toString()
            fun fail(message: String): Nothing = throw ConfigFileException(name, listOf(ConfigIssue(null, "", message)))
            if (file.notExists()) fail("file not found")
            if (file.isDirectory()) fail("this is a directory, not a file")
            val size = file.fileSize()
            if (size > MAX_SIZE) fail("file is too large ($size bytes, at most $MAX_SIZE)")
            val text = try {
                file.readText()
            } catch (e: IOException) {
                fail("cannot read the file (is it UTF-8 text?): ${e.message}")
            }
            return parse(text, name, file.toAbsolutePath().normalize().parent)
        }

        fun parse(text: String, name: String = "<config>", baseDir: Path? = null): ConfigLayer {
            val reader = YamlConfigReader(baseDir)
            val layer = reader.document(text)
            if (reader.issues.isNotEmpty() || layer == null) throw ConfigFileException(name, reader.issues.sortedBy { it.line ?: 0 })
            return layer
        }

        private fun join(path: String, key: String) = if (path.isEmpty()) key else "$path.$key"

        private fun describe(node: Node): String = when (node) {
            is MappingNode -> "a mapping"
            is SequenceNode -> "a list"
            is ScalarNode -> when (node.tag) {
                Tag.NULL -> "an empty value"
                Tag.BOOL -> "the boolean '${node.value}'"
                Tag.INT, Tag.FLOAT -> "the number '${node.value}'"
                else -> "the text '${node.value}'"
            }

            else -> "an unsupported node"
        }

        private fun suggest(value: String, candidates: Collection<String>): String {
            val best = candidates.minByOrNull { distance(value, it) }
                ?.takeIf { distance(value, it) <= maxOf(1, it.length / 3) }
                ?: candidates.singleOrNull { value.length >= 3 && it.startsWith(value, ignoreCase = true) }
            return best?.let { " (did you mean '$it'?)" }.orEmpty()
        }

        private fun distance(a: String, b: String): Int {
            val d = Array(a.length + 1) { i -> IntArray(b.length + 1) { j -> if (i == 0) j else if (j == 0) i else 0 } }
            for (i in 1..a.length) for (j in 1..b.length) {
                val cost = if (a[i - 1].equals(b[j - 1], ignoreCase = true)) 0 else 1
                d[i][j] = minOf(d[i - 1][j] + 1, d[i][j - 1] + 1, d[i - 1][j - 1] + cost)
                if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) d[i][j] = minOf(d[i][j], d[i - 2][j - 2] + 1)
            }
            return d[a.length][b.length]
        }
    }

    private fun issue(node: Node?, path: String, message: String) {
        issues += ConfigIssue(node?.startMark?.orElse(null)?.line?.plus(1), path, message)
    }

    private inline fun <T> check(node: Node, path: String, parse: () -> T): T? = try {
        parse()
    } catch (e: IllegalArgumentException) {
        issue(node, path, e.message ?: "invalid value")
        null
    }

    private class Entry(val key: Node, val value: Node)

    private inner class Section(val node: Node, val path: String, private val entries: Map<String, Entry>) {
        val keys: Set<String> get() = entries.keys
        operator fun get(key: String): Node? = entries[key]?.value
        fun keyNode(key: String): Node? = entries[key]?.key
        fun at(key: String) = join(path, key)

        fun required(key: String, hint: String = ""): Node? =
            this[key] ?: null.also { issue(node, path, "missing '$key'$hint") }

        fun only(allowed: Collection<String>, owner: String) {
            for (key in keys - allowed.toSet()) {
                val takes = if (allowed.isEmpty()) "takes no other keys" else "takes ${allowed.joinToString(", ") { "'$it'" }}"
                issue(keyNode(key), at(key), "$owner does not take '$key'; it $takes")
            }
        }
    }

    private fun section(node: Node, path: String, known: Collection<String>): Section? {
        if (node !is MappingNode) {
            issue(node, path, "expected a mapping (key: value), got ${describe(node)}")
            return null
        }
        if (node.value.isEmpty()) {
            issue(node, path, "'$path' is empty; fill it in or remove it")
            return null
        }
        val entries = linkedMapOf<String, Entry>()
        for (tuple in node.value) {
            val keyNode = tuple.keyNode
            val key = (keyNode as? ScalarNode)?.takeIf { it.tag == Tag.STR }?.value
            when (key) {
                null -> issue(keyNode, path, "keys must be plain names, got ${describe(keyNode)}")
                in entries -> issue(keyNode, join(path, key), "duplicate key '$key'")
                !in known -> issue(keyNode, join(path, key), "unknown key '$key'${suggest(key, known)}")
                else -> entries[key] = Entry(keyNode, tuple.valueNode)
            }
        }
        return Section(node, path, entries)
    }

    private fun list(node: Node, path: String): List<Node>? {
        if (node !is SequenceNode) {
            issue(node, path, "expected a list, got ${describe(node)}")
            return null
        }
        if (node.value.isEmpty()) {
            issue(node, path, "'$path' is empty; fill it in or remove it")
            return null
        }
        return node.value
    }

    private fun text(node: Node, path: String): String? {
        if (node !is ScalarNode) {
            issue(node, path, "expected text, got ${describe(node)}")
            return null
        }
        when (node.tag) {
            Tag.STR -> return node.value
            Tag.NULL -> issue(node, path, "missing value")
            Tag.INT, Tag.FLOAT, Tag.BOOL -> issue(node, path, "expected text, got ${describe(node)}; put it in quotes")
            else -> issue(node, path, "unsupported tag ${node.tag}")
        }
        return null
    }

    private fun <T> value(node: Node, path: String, parse: (String) -> T): T? {
        val text = text(node, path) ?: return null
        return check(node, path) { parse(text) }
    }

    // a file, or `false` to write no log
    private fun logFile(node: Node, path: String): Path? {
        if (node is ScalarNode && node.tag == Tag.BOOL) {
            if (node.value.equals("false", ignoreCase = true)) return NoOpPath
            issue(node, path, "expected a file, or false to write no log")
            return null
        }
        return value(node, path) { Path(Values.text(it, "the log file")) }?.let(::relativeToFile)
    }

    // a relative path in a config file means relative to the file's directory, not to the working directory
    private fun relativeToFile(path: Path): Path =
        if (path.isAbsolute || baseDir == null) path else baseDir.resolve(path).normalize()

    private fun boolean(node: Node, path: String): Boolean? {
        if (node is ScalarNode && node.tag == Tag.BOOL) return node.value.equals("true", ignoreCase = true)
        issue(node, path, "expected true or false, got ${describe(node)}")
        return null
    }

    private fun integer(node: Node, path: String): Int? {
        val number = (node as? ScalarNode)?.takeIf { it.tag == Tag.INT }?.value?.toIntOrNull()
        if (number == null) issue(node, path, "expected a whole number, got ${describe(node)}")
        return number
    }

    private fun document(text: String): ConfigLayer? {
        val root = try {
            Compose(settings).composeString(text).orElse(null)
        } catch (e: YamlEngineException) {
            val marked = e as? MarkedYamlEngineException
            val message = marked?.let { listOfNotNull(it.context, it.problem).joinToString(", ") } ?: e.message
            issues += ConfigIssue(marked?.problemMark?.orElse(null)?.line?.plus(1), "", "not valid YAML: $message")
            return null
        }
        if (root == null || (root is ScalarNode && root.tag == Tag.NULL)) {
            issues += ConfigIssue(null, "", "the file is empty")
            return null
        }
        val doc = section(root, "", ROOT_KEYS) ?: return null

        val version = doc["version"]
        if (version == null) issue(root, "version", "missing 'version' (add 'version: $VERSION' at the top)")
        else integer(version, "version")?.let {
            if (it != VERSION) issue(version, "version", "unsupported version $it; this git-rewriter reads version $VERSION")
        }

        val scope = doc["scope"]?.let { scope(it, "scope") } ?: ConfigLayer()
        val options = doc["options"]?.let { options(it, "options") } ?: ConfigLayer()
        return scope.copy(
            repository = doc["repository"]?.let { node -> value(node, "repository") { Values.text(it, "the repository") } },
            input = doc["input"]?.let { input(it, "input") },
            rules = doc["rules"]?.let { rules(it, "rules") },
            output = doc["output"]?.let { output(it, "output") },
            dryRun = options.dryRun,
            verbose = options.verbose,
            backup = options.backup,
            logLevel = options.logLevel,
            logFile = options.logFile,
            removeEmptyCommits = options.removeEmptyCommits,
            commitMap = options.commitMap
        )
    }

    private fun input(node: Node, path: String): RewriteInput.Selection? {
        val s = section(node, path, INPUT_KEYS) ?: return null
        val branches = s["branches"]
        val upTo = s["up-to"]
        if (branches != null && upTo != null) {
            issue(s.keyNode("up-to"), s.at("up-to"), "give either 'branches' or 'up-to', not both")
            return null
        }
        if (upTo != null) return value(upTo, s.at("up-to"), Values::revision)?.let(RewriteInput.Selection::UpTo)
        if (branches == null) return null

        // a single branch may be written without a list
        val items = if (branches is ScalarNode) listOf(branches) else list(branches, s.at("branches")) ?: return null
        val names = items.mapIndexed { i, item -> item to value(item, "${s.at("branches")}[$i]", Values::branch) }
        val seen = mutableSetOf<String>()
        for ([i, pair] in names.withIndex()) {
            val [item, name] = pair
            if (name != null && !seen.add(name)) issue(item, "${s.at("branches")}[$i]", "branch '$name' is listed twice")
        }
        if (names.any { it.second == null }) return null
        return RewriteInput.Selection.Branches(names.map { it.second!! })
    }

    private fun scope(node: Node, path: String): ConfigLayer? {
        val s = section(node, path, SCOPE_KEYS) ?: return null
        val range = s["range"]?.let { range(it, s.at("range")) }
        val since = s["since"]?.let { value(it, s.at("since"), Values::time) }
        val until = s["until"]?.let { value(it, s.at("until"), Values::time) }
        if (since != null && until != null && since.instant.isAfter(until.instant)) {
            issue(s["since"], s.at("since"), "since '${since.text}' is after until '${until.text}', so nothing would match")
        }
        val [conditions, match] = group(s)
        return ConfigLayer(range = range, since = since, until = until, conditions = conditions, match = match)
    }

    private fun range(node: Node, path: String): RewriteScope.CommitRange? {
        if (node is ScalarNode) return value(node, path, Values::range)
        val s = section(node, path, RANGE_KEYS) ?: return null
        val from = s["from"]?.let { value(it, s.at("from"), Values::revision) }
        val to = s["to"]?.let { value(it, s.at("to"), Values::revision) }
        if (from == null && to == null) return null
        return RewriteScope.CommitRange(from, to)
    }

    private fun group(s: Section, required: Boolean = false): Pair<List<CommitMatcher>?, MatchMode?> {
        val match = s["match"]?.let { value(it, s.at("match"), Values::match) }
        val conditions = s["conditions"]?.let { node ->
            val items = list(node, s.at("conditions")) ?: return@let null
            val read = items.mapIndexed { i, item -> condition(item, "${s.at("conditions")}[$i]") }
            if (null in read) null else read.filterNotNull()
        }
        if (s["conditions"] == null) {
            if (required) issue(s.node, s.path, "missing 'conditions'")
            else if (s["match"] != null) issue(s["match"], s.at("match"), "'match' has no conditions to combine; add 'conditions'")
        }
        if (match != null && conditions != null) check(s["match"]!!, s.at("match")) { match.group(conditions) }
        return conditions to match
    }

    private fun condition(node: Node, path: String): CommitMatcher? {
        val s = section(node, path, listOf("field") + ConditionField.entries.map { it.key }.distinct()) ?: return null
        val fieldNode = s.required("field", " (one of ${ConditionField.ids.joinToString(", ")})") ?: return null
        val field = value(fieldNode, s.at("field")) {
            ConditionField.byId(it) ?: throw IllegalArgumentException(
                "unknown field '$it'${suggest(it, ConditionField.ids)}; use ${ConditionField.ids.joinToString(", ")}"
            )
        } ?: return null
        s.only(listOf("field", field.key), "field '${field.id}'")
        val pattern = s.required(field.key, " (field '${field.id}' is matched by a ${field.key})") ?: return null
        return value(pattern, s.at(field.key), field::matcher)
    }

    private fun rules(node: Node, path: String): List<RuleSpec>? {
        val items = list(node, path) ?: return null
        val rules = items.mapIndexed { i, item -> rule(item, "$path[$i]") }
        val names = mutableMapOf<String, Int>()
        for ([i, rule] in rules.withIndex()) {
            val name = rule?.name ?: continue
            val first = names.putIfAbsent(name, i)
            if (first != null) issue(items[i], "$path[$i].name", "rule name '$name' is already used by rules[$first]")
        }
        return if (null in rules) null else rules.filterNotNull()
    }

    private fun rule(node: Node, path: String): RuleSpec? {
        val s = section(node, path, RULE_KEYS) ?: return null
        val name = s["name"]?.let { value(it, s.at("name")) { v -> Values.text(v, "a rule name") } }
        val action = s.required("action", " (what the rule does, e.g. 'action: { type: drop }')")
            ?.let { action(it, s.at("action")) }
        var conditions: List<CommitMatcher> = emptyList()
        var match: MatchMode? = null
        s["if"]?.let { node ->
            val condition = section(node, s.at("if"), GROUP_KEYS) ?: return null
            val [read, mode] = group(condition, required = true)
            conditions = read ?: return null
            match = mode
        }
        return action?.let { RuleSpec(it, conditions, match, name) }
    }

    private fun action(node: Node, path: String): RewriteAction? {
        val s = section(node, path, listOf("type") + ActionType.allKeys) ?: return null
        val typeNode = s.required("type", " (one of ${ActionType.ids.joinToString(", ")})") ?: return null
        val type = value(typeNode, s.at("type")) {
            ActionType.byId(it) ?: throw IllegalArgumentException(
                "unknown action '$it'${suggest(it, ActionType.ids)}; use ${ActionType.ids.joinToString(", ")}"
            )
        } ?: return null
        s.only(listOf("type") + type.keys, "action '${type.id}'")
        val params = type.keys.associateWith { key -> s.required(key) }
        if (null in params.values) return null
        fun <T> param(key: String, parse: (String) -> T): T? = value(params.getValue(key)!!, s.at(key), parse)

        return when (type) {
            ActionType.SET_AUTHOR -> param("value", Values::ident)?.let(RewriteAction::SetAuthor)
            ActionType.SET_COMMITTER -> param("value", Values::ident)?.let(RewriteAction::SetCommitter)
            ActionType.REMOVE_PATH -> param("glob", Values::glob)?.let(RewriteAction::RemovePath)
            ActionType.DROP -> RewriteAction.Drop
            ActionType.MAILMAP -> param("file") { Values.mailmap(relativeToFile(Path(Values.text(it, "the mailmap file")))) }
            ActionType.REPLACE_MESSAGE -> {
                val regex = param("regex", Values::regex) ?: return null
                param("replacement") { Values.replacement(regex, it) }?.let { ReplaceMessage(regex, it) }
            }

        }
    }

    private fun output(node: Node, path: String): RewriteOutput? {
        val s = section(node, path, OUTPUT_KEYS) ?: return null
        val typeNode = s.required("type", " (one of ${OUTPUT_TYPES.keys.joinToString(", ")})") ?: return null
        val type = value(typeNode, s.at("type")) {
            require(it in OUTPUT_TYPES) { "unknown output type '$it'${suggest(it, OUTPUT_TYPES.keys)}; use ${OUTPUT_TYPES.keys.joinToString(", ")}" }
            it
        } ?: return null
        val keys = OUTPUT_TYPES.getValue(type)
        s.only(listOf("type") + keys, "output '$type'")
        val param = keys.singleOrNull()?.let { s.required(it) ?: return null }
        return when (type) {
            "in-place" -> RewriteOutput.InPlace
            "branch" -> value(param!!, s.at("name"), Values::branch)?.let(RewriteOutput::Branch)
            else -> value(param!!, s.at("path")) { Path(Values.text(it, "the output path")) }?.let(RewriteOutput::Repository)
        }
    }

    private fun options(node: Node, path: String): ConfigLayer? {
        val s = section(node, path, OPTION_KEYS) ?: return null
        return ConfigLayer(
            dryRun = s["dry-run"]?.let { boolean(it, s.at("dry-run")) },
            verbose = s["verbose"]?.let { boolean(it, s.at("verbose")) },
            backup = s["backup"]?.let { boolean(it, s.at("backup")) },
            logLevel = s["log-level"]?.let { value(it, s.at("log-level"), LogLevel::parse) },
            logFile = s["log-file"]?.let { logFile(it, s.at("log-file")) },
            removeEmptyCommits = s["remove-empty-commits"]?.let { boolean(it, s.at("remove-empty-commits")) },
            commitMap = s["commit-map"]?.let { value(it, s.at("commit-map")) { Path(Values.text(it, "the commit map file")) }?.let(::relativeToFile) }
        )
    }
}