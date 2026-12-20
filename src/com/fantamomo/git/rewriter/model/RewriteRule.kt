package com.fantamomo.git.rewriter.model

data class RewriteRule(
    val name: String?,
    val action: RewriteAction,
    val condition: GroupMatcher<CommitMatcher> = GroupMatcher.Any,
)
