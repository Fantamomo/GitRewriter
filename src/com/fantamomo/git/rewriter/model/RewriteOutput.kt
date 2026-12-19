package com.fantamomo.git.rewriter.model

import java.nio.file.Path

// where the rewritten history goes
sealed interface RewriteOutput {
    // move the inputs refs to the rewritten commits
    data object InPlace : RewriteOutput

    // leave existing refs alone and point a new branch [name] at the rewritten head
    data class Branch(val name: String) : RewriteOutput

    // write the rewritten history into a new repository at [path]
    data class Repository(val path: Path) : RewriteOutput
}
