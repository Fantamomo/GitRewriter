package com.fantamomo.git.rewriter.model

// Input -> Scope -> Rules -> Output, the plan of a rewrite operation
data class RewritePlan(
    // the input
    val input: RewriteInput,
    // what of the input we should match
    val scope: RewriteScope,
    // the rules we should apply
    val rules: List<RewriteRule>,
    // where the result goes
    val output: RewriteOutput,
    val options: RewriteOptions = RewriteOptions.DEFAULT,
) {
    init {
        require(rules.isNotEmpty()) { "at least one rule is required" /*, because without one we cannot rewrite anything */ }
    }
}
