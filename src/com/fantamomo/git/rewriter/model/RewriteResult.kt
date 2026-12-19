package com.fantamomo.git.rewriter.model

data class RewriteResult(
    val visitedCommits: Int,
    val rewrittenCommits: Int,
    val droppedCommits: Int,
    val updatedRefs: Map<String, String>,
    val matchedCommits: Int = 0,
    val previewOnly: Boolean = false,
)
