package com.fantamomo.git.rewriter.model

import org.eclipse.jgit.revwalk.RevCommit
import java.nio.file.FileSystems
import java.nio.file.Path as FilePath

class CommitContext(val commit: RevCommit, paths: () -> Set<String>) {
    val changedPaths by lazy(paths)
}

fun interface CommitMatcher : Matcher {
    fun matches(context: CommitContext): Boolean

    data class Author(val pattern: Regex) : CommitMatcher {
        override fun matches(context: CommitContext) = with(context.commit.authorIdent) {
            pattern.containsMatchIn(name) || pattern.containsMatchIn(emailAddress)
        }
    }

    data class Committer(val pattern: Regex) : CommitMatcher {
        override fun matches(context: CommitContext) = with(context.commit.committerIdent) {
            pattern.containsMatchIn(name) || pattern.containsMatchIn(emailAddress)
        }
    }

    data class Message(val pattern: Regex) : CommitMatcher {
        override fun matches(context: CommitContext) = pattern.containsMatchIn(context.commit.fullMessage)
    }

    data class Path(val glob: String) : CommitMatcher {
        private val matcher by lazy { FileSystems.getDefault().getPathMatcher("glob:$glob") }
        override fun matches(context: CommitContext) = context.changedPaths.any { matcher.matches(FilePath.of(it)) }
    }

    data class Hash(val prefix: String) : CommitMatcher {
        override fun matches(context: CommitContext) = context.commit.name.startsWith(prefix, ignoreCase = true)
    }
}
