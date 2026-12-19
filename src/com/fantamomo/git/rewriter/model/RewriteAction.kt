package com.fantamomo.git.rewriter.model

sealed interface RewriteAction {
    data class SetAuthor(val ident: PersonIdent) : RewriteAction

    data class SetCommitter(val ident: PersonIdent) : RewriteAction

    // replaces every match of [pattern] in the message with [replacement] (`$1` group refs allowed)
    data class ReplaceMessage(val pattern: Regex, val replacement: String) : RewriteAction

    // removes every file matching the glob [glob] from the commit's tree
    data class RemovePath(val glob: String) : RewriteAction

    // removes the commit; its children are re-parented onto its parents
    data object Drop : RewriteAction
}
