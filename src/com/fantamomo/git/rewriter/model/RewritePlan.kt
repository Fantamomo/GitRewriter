package com.fantamomo.git.rewriter.model

import java.nio.file.Path

data class RewritePlan(
    val source: Path,
    val target: Any,
    val rules: List<Any>,
    val output: Any,
    val options: RewriteOptions = RewriteOptions.DEFAULT
)