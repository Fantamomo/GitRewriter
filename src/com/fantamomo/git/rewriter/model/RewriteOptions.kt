package com.fantamomo.git.rewriter.model

import java.nio.file.Path
import kotlin.io.path.Path

data class RewriteOptions(
    // compute and report the result, but change nothing on disk
    val dryRun: Boolean = false,
    // report every rewritten commit
    val verbose: Boolean = false,
    // keep the old refs under `refs/original/` when rewriting in place
    val backup: Boolean = true,
    // the log level of the log file
    val logLevel: LogLevel = LogLevel.INFO,
    // where we should write the logs, if [NoOpPath] no logs will be written, default to the current directory
    val logFile: Path = DEFAULT_LOG_FILE,
    // when removing files, should we remove commits that would be empty otherwise
    val removeEmptyCommits: Boolean = true,
    // where we should write the commit map, if null no map will be written
    val commitMap: Path? = null,
) {
    companion object {
        val DEFAULT_LOG_FILE = Path("git-rewriter.log")

        val DEFAULT = RewriteOptions()
    }
}
