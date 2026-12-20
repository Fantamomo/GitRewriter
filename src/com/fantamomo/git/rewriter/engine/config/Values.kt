package com.fantamomo.git.rewriter.engine.config

import com.fantamomo.git.rewriter.model.Mailmap
import com.fantamomo.git.rewriter.model.PersonIdent
import com.fantamomo.git.rewriter.model.RewriteAction
import com.fantamomo.git.rewriter.model.RewriteScope
import org.eclipse.jgit.lib.Repository
import java.nio.file.FileSystems
import java.nio.file.Path
import java.time.*
import java.util.regex.PatternSyntaxException
import kotlin.io.path.useLines

/**
 * Parses and checks single values. Shared by the command line and config files, so both accept exactly the same.
 * Every function throws [IllegalArgumentException] with a message meant for the user.
 */
internal object Values {
    fun text(value: String, what: String): String {
        require(value.isNotBlank()) { "$what must not be empty" }
        return value
    }

    fun regex(value: String): Regex = try {
        Regex(value)
    } catch (e: PatternSyntaxException) {
        throw IllegalArgumentException("invalid regex '$value': ${e.description}", e)
    }

    fun glob(value: String): String {
        text(value, "a glob")
        try {
            FileSystems.getDefault().getPathMatcher("glob:$value")
        } catch (e: PatternSyntaxException) {
            throw IllegalArgumentException("invalid glob '$value': ${e.description}", e)
        }
        return value
    }

    private val HASH_PREFIX = Regex("[0-9a-fA-F]{1,64}")

    fun hashPrefix(value: String): String {
        require(HASH_PREFIX.matches(value)) { "'$value' is not a commit id prefix (hex digits only)" }
        return value
    }

    fun branch(value: String): String {
        text(value, "a branch name")
        require(!value.startsWith("refs/")) { "give the branch name without 'refs/heads/': '$value'" }
        require(Repository.isValidRefName("refs/heads/$value")) { "'$value' is not a valid branch name" }
        return value
    }

    fun revision(value: String): String = text(value.trim(), "a revision")

    fun ident(value: String): PersonIdent = PersonIdent.parse(value)

    fun range(value: String): RewriteScope.CommitRange {
        require(".." in value) { "expected <from>..<to>, got '$value'" }
        val from = value.substringBefore("..").ifBlank { null }
        val to = value.substringAfter("..").ifBlank { null }
        require(from != null || to != null) { "a range needs at least one end" }
        require(to?.contains("..") != true) { "a range has exactly one '..': '$value'" }
        return RewriteScope.CommitRange(from, to)
    }

    fun time(value: String): TimeSpec {
        val zone = ZoneId.systemDefault()
        val instant = runCatching { Instant.parse(value) }.getOrNull()
            ?: runCatching { OffsetDateTime.parse(value).toInstant() }.getOrNull()
            ?: runCatching { LocalDateTime.parse(value).atZone(zone).toInstant() }.getOrNull()
            ?: runCatching { LocalDate.parse(value).atStartOfDay(zone).toInstant() }.getOrNull()
            ?: throw IllegalArgumentException("invalid date '$value': use 2026-01-31, 2026-01-31T12:00 or 2026-01-31T12:00:00Z")
        return TimeSpec(value, instant)
    }

    fun match(value: String): MatchMode = MatchMode.parse(value)

    /** Checks `$1` / `${name}` references and escapes in a [Regex.replace] replacement against [pattern]. */
    fun replacement(pattern: Regex, value: String): String {
        // the empty alternative always matches "", so the replacement is parsed against the pattern's groups
        val probe = Regex("(?:${pattern.pattern})|")
        try {
            val _ = probe.replace("", value)
        } catch (e: RuntimeException) {
            throw IllegalArgumentException("invalid replacement '$value' for regex '${pattern.pattern}': ${e.message}", e)
        }
        return value
    }

    fun mailmap(path: Path): RewriteAction.ApplyMailmap {
        val mailmap = try {
            path.useLines {
                Mailmap.parse(it)
            }
        } catch (e: Exception) {
            throw IllegalArgumentException("invalid mailmap file '${path.toAbsolutePath()}': ${e.message}", e)
        }
        return RewriteAction.ApplyMailmap(path, mailmap)
    }
}
