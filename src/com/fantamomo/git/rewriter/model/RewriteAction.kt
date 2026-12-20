package com.fantamomo.git.rewriter.model

import org.eclipse.jgit.lib.CommitBuilder
import org.eclipse.jgit.revwalk.RevCommit
import java.nio.file.FileSystems
import java.nio.file.Path as FilePath

class CommitEdit(
    val original: RevCommit,
    val builder: CommitBuilder,
    val trees: TreeStore,
    val commitContext: CommitContext,
    val plan: RewritePlan
) {
    var dropped = false
        private set

    fun drop() { dropped = true }
}

fun interface RewriteAction {
    /** Edit the shared builder in rule order. Keep side effects out of dry runs. */
    fun apply(edit: CommitEdit)

    sealed interface Pending : RewriteAction {
        override fun apply(edit: CommitEdit): Unit = error("Action $this is not implemented")
    }

    data class SetAuthor(val ident: PersonIdent) : RewriteAction {
        override fun apply(edit: CommitEdit) {
            edit.builder.author = ident.toGitPersonIdent(edit.original.authorIdent)
        }
    }

    data class SetCommitter(val ident: PersonIdent) : RewriteAction {
        override fun apply(edit: CommitEdit) {
            edit.builder.committer = ident.toGitPersonIdent(edit.original.committerIdent)
        }
    }

    data class ApplyMailmap(val file: FilePath, val mailmap: Mailmap) : RewriteAction {
        override fun apply(edit: CommitEdit) {
            edit.builder.author = mailmap.map(edit.builder.author)
            edit.builder.committer = mailmap.map(edit.builder.committer)
        }
    }

    // replaces every match of [pattern] in the message with [replacement] (`$1` group refs allowed)
    data class ReplaceMessage(val pattern: Regex, val replacement: String) : RewriteAction {
        override fun apply(edit: CommitEdit) {
            edit.builder.message = pattern.replace(edit.builder.message, replacement)
        }
    }

    // removes every file matching the glob [glob] from the commit's tree
    data class RemovePath(val glob: String) : RewriteAction {
        private val matcher by lazy { FileSystems.getDefault().getPathMatcher("glob:$glob") }

        override fun apply(edit: CommitEdit) {
            // if all files that changed in this commit match the glob, drop the commit
            // but only if edit.plan.options.removeEmptyCommits is true
            if (edit.plan.options.removeEmptyCommits && edit.commitContext.changedPaths.all { matcher.matches(FilePath.of(it)) }) {
                edit.drop()
                return
            }

            @Suppress("UsePropertyAccessSyntax") // IntelliJ is wrong here
            edit.builder.setTreeId(edit.trees.removeFiles(edit.builder.treeId, this) { matcher.matches(FilePath.of(it)) })
        }
    }

    // removes the commit; its children are re-parented onto its parents
    data object Drop : RewriteAction {
        override fun apply(edit: CommitEdit) {
            edit.drop()
        }
    }
}