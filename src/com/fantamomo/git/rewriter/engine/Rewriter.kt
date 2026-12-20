package com.fantamomo.git.rewriter.engine

import com.fantamomo.git.rewriter.log.Logger
import com.fantamomo.git.rewriter.model.RewritePlan
import com.fantamomo.git.rewriter.model.RewriteResult

// executes a RewritePlan
fun interface Rewriter {
    /** Executes [plan], writing log records to [logger]. The caller owns [logger] and closes it. */
    fun rewrite(plan: RewritePlan, logger: Logger): RewriteResult

    fun rewrite(plan: RewritePlan): RewriteResult = rewrite(plan, Logger.NoOp)

    companion object {
        // placeholder until a real implementation exists
        val NotImplemented = Rewriter { _, _ -> TODO("rewriter is not implemented yet") }
        val Default = DefaultRewriter
    }
}
