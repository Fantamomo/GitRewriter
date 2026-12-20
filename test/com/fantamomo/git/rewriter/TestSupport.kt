package com.fantamomo.git.rewriter

import com.fantamomo.git.rewriter.log.Logger
import com.fantamomo.git.rewriter.model.*
import org.eclipse.jgit.api.Git
import org.eclipse.jgit.lib.ObjectId
import org.eclipse.jgit.lib.Repository
import org.eclipse.jgit.revwalk.RevCommit
import org.eclipse.jgit.revwalk.RevWalk
import org.eclipse.jgit.treewalk.TreeWalk
import java.io.File
import java.time.Instant
import java.time.ZoneId
import kotlin.io.path.createTempDirectory
import org.eclipse.jgit.lib.PersonIdent as GitIdent

/** A throwaway repository on `main` whose commits get fixed identities and dates one hour apart. */
class TestRepo : AutoCloseable {
    val dir: File = createTempDirectory("rewriter-test").toFile()
    val git: Git = Git.init().setDirectory(dir).setInitialBranch("main").call()
    val repo: Repository get() = git.repository

    /** The date the next commit gets, advanced by an hour before each commit. */
    var time: Instant = START
        private set

    /**
     * Commits [files] (path to content; null deletes the path). Without files, writes [message] to `file`.
     * [author] and [committer] are `Name <email>`.
     */
    fun commit(
        message: String,
        vararg files: Pair<String, String?>,
        author: String = "Test <t@example.org>",
        committer: String = author,
    ): RevCommit {
        for ((path, content) in files.ifEmpty { arrayOf("file" to message) }) {
            if (content == null) {
                git.rm().addFilepattern(path).call()
            } else {
                dir.resolve(path).apply { parentFile.mkdirs() }.writeText(content)
                git.add().addFilepattern(path).call()
            }
        }
        time = time.plusSeconds(3600)
        return git.commit().setMessage(message).setSign(false).setAllowEmpty(true)
            .setAuthor(ident(author, time)).setCommitter(ident(committer, time)).call()
    }

    fun ident(value: String, at: Instant = time): GitIdent =
        PersonIdent.parse(value).let { GitIdent(it.name, it.email, at, ZONE) }

    fun plan(
        vararg rules: RewriteRule,
        scope: RewriteScope = RewriteScope.ALL,
        input: RewriteInput.Selection = RewriteInput.Selection.AllRefs,
        output: RewriteOutput = RewriteOutput.InPlace,
        options: RewriteOptions = RewriteOptions(),
    ) = RewritePlan(RewriteInput(dir.toPath(), input), scope, rules.toList(), output, options)

    fun resolve(revision: String): ObjectId? = repo.resolve(revision)

    fun rev(revision: String): RevCommit = RevWalk(repo).use { it.parseCommit(resolve(revision)) }

    /** Messages from [revision] back to the root, first parents only. */
    fun messages(revision: String = "HEAD"): List<String> = generateSequence(rev(revision)) { c ->
        c.parents.firstOrNull()?.let { rev(it.name) }
    }.map { it.fullMessage }.toList()

    fun paths(revision: String = "HEAD"): List<String> = TreeWalk(repo).use { walk ->
        walk.addTree(rev(revision).tree)
        walk.isRecursive = true
        buildList { while (walk.next()) add(walk.pathString) }
    }

    fun has(id: ObjectId): Boolean = repo.newObjectReader().use { it.has(id) }

    override fun close() {
        git.close()
        dir.deleteRecursively()
    }

    companion object {
        val START: Instant = Instant.parse("2026-01-01T00:00:00Z")
        val ZONE: ZoneId = ZoneId.of("Europe/Vienna")

        /** A repository with commits "first", "second" and "third" on `main`. */
        fun linear(vararg messages: String = arrayOf("first", "second", "third")) =
            TestRepo().apply { for (message in messages) commit(message) }
    }
}

fun rule(action: RewriteAction, name: String? = null, vararg conditions: CommitMatcher) =
    RewriteRule(name, action, if (conditions.isEmpty()) GroupMatcher.Any else GroupMatcher.AllOf(conditions.toList()))

fun messageIs(message: String) = CommitMatcher { it.commit.fullMessage == message }

/** Keeps every record that passes [level]. */
class RecordingLogger(override val level: LogLevel = LogLevel.DEBUG) : Logger {
    val records = mutableListOf<Pair<LogLevel, String>>()
    override fun isEnabled(level: LogLevel) = level >= this.level
    override fun log(level: LogLevel, message: String, throwable: Throwable?) {
        records += level to message
    }

    fun messages(level: LogLevel) = records.filter { it.first == level }.map { it.second }
}
