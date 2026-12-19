package com.fantamomo.git.rewriter.engine

import com.fantamomo.git.rewriter.model.RewritePlan
import com.fantamomo.git.rewriter.model.RewriteResult

// executes a RewritePlan
fun interface Rewriter {
    fun rewrite(plan: RewritePlan): RewriteResult

    companion object {
        // placeholder until a real implementation exists
        val NotImplemented = Rewriter { TODO("rewriter is not implemented yet") }
        val Default = DefaultRewriter
    }
}
