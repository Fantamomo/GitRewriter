package com.fantamomo.git.rewriter.util

import com.fantamomo.git.rewriter.log.Logger
import com.fantamomo.git.rewriter.model.LogLevel
import org.eclipse.jgit.lib.BatchingProgressMonitor
import java.time.Duration

class LoggingProgressMonitor(
    val name: String,
    val log: Logger,
    val level: LogLevel = LogLevel.INFO,
) : BatchingProgressMonitor() {
    init {
        showDuration(true)
    }

    override fun onUpdate(taskName: String?, workCurr: Int, duration: Duration?) =
        log(taskName, duration) { append(workCurr) }

    override fun onEndTask(taskName: String?, workCurr: Int, duration: Duration?) =
        log(taskName, duration) { append(workCurr).append(" done") }

    override fun onUpdate(taskName: String?, workCurr: Int, workTotal: Int, percentDone: Int, duration: Duration?) =
        log(taskName, duration) { progress(workCurr, workTotal, percentDone) }

    override fun onEndTask(taskName: String?, workCurr: Int, workTotal: Int, percentDone: Int, duration: Duration?) =
        log(taskName, duration) { progress(workCurr, workTotal, percentDone).append(" done") }

    private fun StringBuilder.progress(workCurr: Int, workTotal: Int, percentDone: Int) =
        append(workCurr).append('/').append(workTotal).append(" (").append(percentDone).append("%)")

    private inline fun log(taskName: String?, duration: Duration?, body: StringBuilder.() -> Unit) {
        if (!log.isEnabled(level)) return
        val message = StringBuilder(name)
        if (!taskName.isNullOrEmpty()) message.append('[').append(taskName).append(']')
        message.append(' ')
        message.body()
        if (duration != null) appendDuration(message, duration)
        log.log(level, message.toString())
    }
}
