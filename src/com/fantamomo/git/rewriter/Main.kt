package com.fantamomo.git.rewriter

import com.fantamomo.git.rewriter.engine.ConfigParseEngine
import com.fantamomo.git.rewriter.engine.config.ConfigParseException
import com.fantamomo.git.rewriter.engine.Rewriter
import com.fantamomo.git.rewriter.log.Logger
import com.fantamomo.git.rewriter.model.ParsedConfig
import java.io.IOException
import java.io.PrintStream
import java.nio.file.FileAlreadyExistsException
import java.nio.file.StandardOpenOption
import kotlin.io.path.writeText
import kotlin.system.exitProcess

fun main(args: Array<String>) {
    // we use exitProcess directly to faster exit the JVM
    exitProcess(run(args))
}

/** Runs the program and returns the exit code: 0 success, 1 rewrite or write failed, 2 invalid arguments or config. */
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

        is ParsedConfig.Validate -> return validate(config, out, err)
        is ParsedConfig.Export -> return export(config, out, err)
        is ParsedConfig.Run -> config.plan
    }

    (
        val visitedCommits, val rewrittenCommits, val droppedCommits,
        val updatedRefs, val matchedCommits, val previewOnly
    ) = try {
        val logger = Logger.open(plan.options) { e ->
            err.println("warning: logging stopped, cannot write the log file '${plan.options.logFile}': ${e.message}")
        }
        logger.use { rewriter.rewrite(plan, it) }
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

private fun validate(config: ParsedConfig.Validate, out: PrintStream, err: PrintStream): Int {
    for (report in config.reports) {
        if (report.valid) {
            val note = if (report.complete) "" else " (partial: no rules, combine it with rules from the command line or another config)"
            out.println("${report.file}: valid$note")
        } else {
            err.println("${report.file}: ${report.problems.size} problem${if (report.problems.size == 1) "" else "s"}")
            for (problem in report.problems) err.println("  $problem")
        }
    }
    return if (config.valid) 0 else 2
}

private fun export(config: ParsedConfig.Export, out: PrintStream, err: PrintStream): Int {
    if (!config.complete) err.println("note: the exported configuration has no rules; combine it with rules before running it")
    val file = config.file
    if (file == null) {
        out.print(config.content)
        out.flush()
        return 0
    }
    val options = if (config.overwrite) arrayOf(StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE)
    else arrayOf(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)
    try {
        file.writeText(config.content, Charsets.UTF_8, *options)
    } catch (_: FileAlreadyExistsException) {
        err.println("error: '$file' already exists; add --force to overwrite it")
        return 2
    } catch (e: IOException) {
        err.println("error: cannot write '$file': ${e.message}")
        return 1
    }
    err.println("exported to $file")
    return 0
}
