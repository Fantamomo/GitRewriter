package com.fantamomo.git.rewriter.model

data class RewriteRule(
    val action: RewriteAction,
    val condition: GroupMatcher<CommitMatcher> = GroupMatcher.Any,
)
