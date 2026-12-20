package com.fantamomo.git.rewriter

import com.fantamomo.git.rewriter.log.Logger
import com.fantamomo.git.rewriter.model.LogLevel
import com.fantamomo.git.rewriter.util.LoggingProgressMonitor
import org.eclipse.jgit.lib.ProgressMonitor
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LoggingProgressMonitorTest {
    private class Recording(override val level: LogLevel) : Logger {
        val records = mutableListOf<Pair<LogLevel, String>>()
        override fun isEnabled(level: LogLevel) = level >= this.level
        override fun log(level: LogLevel, message: String, throwable: Throwable?) {
            records += level to message
        }
    }

    @Test
    fun `logs the end of a task with a known total`() {
        val log = Recording(LogLevel.DEBUG)
        LoggingProgressMonitor("publish", log).run {
            beginTask("updating refs", 4)
            update(4)
            endTask()
        }
        val (level, message) = log.records.last()
        assertEquals(LogLevel.INFO, level)
        assertTrue(message.startsWith("publish[updating refs] 4/4 (100%) done"), message)
    }

    @Test
    fun `logs the end of a task with an unknown total`() {
        val log = Recording(LogLevel.DEBUG)
        LoggingProgressMonitor("rewrite", log, LogLevel.DEBUG).run {
            beginTask("processing commits", ProgressMonitor.UNKNOWN)
            repeat(3) { update(1) }
            endTask()
        }
        val (level, message) = log.records.last()
        assertEquals(LogLevel.DEBUG, level)
        assertTrue(message.startsWith("rewrite[processing commits] 3 done"), message)
    }

    @Test
    fun `writes nothing when the level is disabled`() {
        val log = Recording(LogLevel.WARNING)
        LoggingProgressMonitor("publish", log).run {
            beginTask("updating refs", 1)
            update(1)
            endTask()
        }
        assertEquals(emptyList(), log.records)
    }
}
