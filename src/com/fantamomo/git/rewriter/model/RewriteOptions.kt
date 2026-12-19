package com.fantamomo.git.rewriter.model

data class RewriteOptions(
    // compute and report the result, but change nothing on disk
    val dryRun: Boolean = false,
    // report every rewritten commit
    val verbose: Boolean = false,
    // keep the old refs under `refs/original/` when rewriting in place
    val backup: Boolean = true,
) {
    companion object {
        val DEFAULT = RewriteOptions()
    }
}
