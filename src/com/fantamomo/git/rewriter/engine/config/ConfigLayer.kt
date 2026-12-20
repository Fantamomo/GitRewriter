package com.fantamomo.git.rewriter.engine.config

import com.fantamomo.git.rewriter.model.*
import com.fantamomo.git.rewriter.model.GroupMatcher.*
import java.nio.file.Path
import java.time.Instant

data class ConfigLayer(
    val repository: String? = null,
    val input: RewriteInput.Selection? = null,
    val range: RewriteScope.CommitRange? = null,
    val since: TimeSpec? = null,
    val until: TimeSpec? = null,
    val conditions: List<CommitMatcher>? = null,
    val match: MatchMode? = null,
    val rules: List<RuleSpec>? = null,
    val output: RewriteOutput? = null,
    val dryRun: Boolean? = null,
    val verbose: Boolean? = null,
    val backup: Boolean? = null,
    val logLevel: LogLevel? = null,
    val logFile: Path? = null,
    val removeEmptyCommits: Boolean? = null,
    val commitMap: Path? = null
) {
    val settings: Set<Setting>
        get() = Setting.entries.filterTo(linkedSetOf()) { it.get(this) != null }

    val hasRules: Boolean get() = !rules.isNullOrEmpty()
}

enum class Setting(val description: String, val get: (ConfigLayer) -> Any?) {
    REPOSITORY("repository", { it.repository }),
    INPUT("input (--branch or --up-to)", { it.input }),
    RANGE("--range", { it.range }),
    SINCE("--since", { it.since }),
    UNTIL("--until", { it.until }),
    CONDITIONS("scope conditions", { it.conditions }),
    MATCH("--match", { it.match }),
    RULES("rules", { it.rules }),
    OUTPUT("output (--in-place, --to-branch or --output)", { it.output }),
    DRY_RUN("--dry-run / --no-dry-run", { it.dryRun }),
    VERBOSE("--verbose / --no-verbose", { it.verbose }),
    BACKUP("--backup / --no-backup", { it.backup }),
    LOG_LEVEL("--log-level", { it.logLevel }),
    LOG_FILE("--log-file / --no-log-file", { it.logFile }),
    REMOVE_EMPTY_COMMITS("--remove-empty-commits / --no-remove-empty-commits", { it.removeEmptyCommits }),
    COMMIT_MAP("--commit-map", { it.commitMap }),
}

sealed interface ConfigSource {
    data object CommandLine : ConfigSource {
        override fun toString() = "the command line"
    }

    data class File(val path: Path) : ConfigSource {
        override fun toString() = "config file '$path'"
    }
}

data class TimeSpec(val text: String, val instant: Instant)

data class RuleSpec(
    val action: RewriteAction,
    val conditions: List<CommitMatcher> = emptyList(),
    val match: MatchMode? = null,
    val name: String? = null,
) {
    fun label(index: Int) = name?.let { "rule ${index + 1} '$it'" } ?: "rule ${index + 1}"
}

data class MatchMode(val kind: Kind, val count: Int? = null) {
    enum class Kind(val id: String, val counted: Boolean) {
        ALL("all", false),
        ANY("any", false),
        NONE("none", false),
        AT_LEAST("at-least", true),
        AT_MOST("at-most", true),
        EXACTLY("exactly", true),
    }

    init {
        require(kind.counted == (count != null)) { "'${kind.id}' ${if (kind.counted) "needs" else "takes no"} count" }
        require(count == null || count > 0) { "the count must be greater than 0" }
    }

    override fun toString() = if (count == null) kind.id else "${kind.id}:$count"

    fun <T : Matcher> group(matchers: List<T>): GroupMatcher<T> {
        if (matchers.isEmpty()) return GroupMatcher.Any
        if (kind == Kind.AT_LEAST || kind == Kind.EXACTLY) require(count!! <= matchers.size) {
            "'$this' needs at least $count conditions, but ${if (matchers.size == 1) "only 1 is" else "only ${matchers.size} are"} given"
        }
        return when (kind) {
            Kind.ALL -> AllOf(matchers)
            Kind.ANY -> AnyOf(matchers)
            Kind.NONE -> NoneOf(matchers)
            Kind.AT_LEAST -> AtLeast(matchers, count!!)
            Kind.AT_MOST -> AtMost(matchers, count!!)
            Kind.EXACTLY -> Exactly(matchers, count!!)
        }
    }

    companion object {
        val ALL = MatchMode(Kind.ALL)
        private const val HINT = "use all, any, none, at-least:N, at-most:N or exactly:N"

        fun parse(text: String): MatchMode {
            val id = text.substringBefore(':')
            val kind = Kind.entries.find { it.id == id } ?: throw IllegalArgumentException("unknown mode '$text': $HINT")
            if (!kind.counted) {
                require(':' !in text) { "'$id' takes no count: $HINT" }
                return MatchMode(kind)
            }
            val count = text.substringAfter(':', "").toIntOrNull()
                ?: throw IllegalArgumentException("'$id' needs a count, e.g. $id:2")
            require(count > 0) { "the count of '$text' must be greater than 0" }
            return MatchMode(kind, count)
        }
    }
}

enum class ConditionField(val id: String, val key: String, private val make: (String) -> CommitMatcher) {
    AUTHOR("author", "regex", { CommitMatcher.Author(Values.regex(it)) }),
    COMMITTER("committer", "regex", { CommitMatcher.Committer(Values.regex(it)) }),
    MESSAGE("message", "regex", { CommitMatcher.Message(Values.regex(it)) }),
    PATH("path", "glob", { CommitMatcher.Path(Values.glob(it)) }),
    HASH("hash", "prefix", { CommitMatcher.Hash(Values.hashPrefix(it)) });

    fun matcher(value: String): CommitMatcher = make(value)

    companion object {
        val ids = entries.map { it.id }

        fun byId(id: String): ConditionField? = entries.find { it.id == id }

        fun of(matcher: CommitMatcher): Pair<ConditionField, String>? = when (matcher) {
            is CommitMatcher.Author -> AUTHOR to matcher.pattern.pattern
            is CommitMatcher.Committer -> COMMITTER to matcher.pattern.pattern
            is CommitMatcher.Message -> MESSAGE to matcher.pattern.pattern
            is CommitMatcher.Path -> PATH to matcher.glob
            is CommitMatcher.Hash -> HASH to matcher.prefix
            else -> null
        }
    }
}

enum class ActionType(val id: String, val keys: List<String>) {
    SET_AUTHOR("set-author", listOf("value")),
    SET_COMMITTER("set-committer", listOf("value")),
    REPLACE_MESSAGE("replace-message", listOf("regex", "replacement")),
    REMOVE_PATH("remove-path", listOf("glob")),
    MAILMAP("mailmap", listOf("file")),
    DROP("drop", emptyList());

    companion object {
        val ids = entries.map { it.id }
        val allKeys = entries.flatMap { it.keys }.toSet()

        fun byId(id: String): ActionType? = entries.find { it.id == id }
    }
}
