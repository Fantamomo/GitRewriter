package com.fantamomo.git.rewriter

import com.fantamomo.git.rewriter.engine.ConfigParseEngine
import com.fantamomo.git.rewriter.engine.ConfigParseException
import com.fantamomo.git.rewriter.engine.Rewriter
import com.fantamomo.git.rewriter.model.ParsedConfig
import java.io.PrintStream
import kotlin.system.exitProcess

fun main(args: Array<String>) {
    // we use exitProcess directly to faster exit the JVM
    exitProcess(run(args))
}

/** Runs the program and returns the exit code: 0 success, 1 rewrite failed, 2 invalid arguments. */
fun run(
    args: Array<String>,
    rewriter: Rewriter = Rewriter.Default,
    out: PrintStream = System.out,
    err: PrintStream = System.err,
): Int {
    val config = try {
        ConfigParseEngine.parse(args)
    } catch (e: ConfigParseException) {
        err.println("error: ${e.message}")
        err.println("Try --help for usage.")
        return 2
    }

    val plan = when (config) {
        ParsedConfig.Help -> {
            out.println(ConfigParseEngine.USAGE)
            return 0
        }

        is ParsedConfig.Run -> config.plan
    }

    (
        val visitedCommits, val rewrittenCommits, val droppedCommits,
        val updatedRefs, val matchedCommits, val previewOnly
    ) = try {
        rewriter.rewrite(plan)
    } catch (e: NotImplementedError) {
        err.println("error: ${e.message}")
        return 1
    } catch (e: Exception) {
        err.println("error: rewrite failed: ${e.message}")
        return 1
    }

    if (previewOnly) {
        out.println("Matched $matchedCommits of $visitedCommits commits. Actions are unimplemented, so only matches are shown.")
        return 0
    }
    val prefix = if (plan.options.dryRun) "would rewrite" else "rewrote"
    out.println("$prefix $rewrittenCommits of $visitedCommits commits, dropped $droppedCommits")
    for ([ref, id] in updatedRefs) {
        out.println("  $ref -> $id")
    }
    return 0
}
