package com.fantamomo.git.rewriter

import com.fantamomo.git.rewriter.log.FileLogger
import com.fantamomo.git.rewriter.log.Logger
import com.fantamomo.git.rewriter.log.debug
import com.fantamomo.git.rewriter.model.LogLevel
import com.fantamomo.git.rewriter.model.RewriteOptions
import com.fantamomo.git.rewriter.util.NoOpPath
import kotlin.io.path.createTempDirectory
import kotlin.io.path.exists
import kotlin.io.path.readLines
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class LoggerTest {
    private val dir = createTempDirectory("git-rewriter-log")

    @Test
    fun `no-op path gives the no-op logger`() {
        assertIs<Logger.NoOp>(Logger.open(RewriteOptions(logFile = NoOpPath)))
        assertIs<FileLogger>(Logger.open(RewriteOptions(logFile = dir.resolve("a.log"))))
    }

    @Test
    fun `records below the level are dropped`() {
        val file = dir.resolve("level.log")
        Logger.open(file, LogLevel.WARNING).use {
            it.debug("d")
            it.info("i")
            it.warning("w")
            it.error("e", IllegalStateException("boom"))
        }
        val lines = file.readLines()
        assertTrue(lines[0].endsWith("WARNING w"), lines[0])
        assertTrue(lines[1].endsWith("ERROR   e"), lines[1])
        assertTrue(lines[2].startsWith("java.lang.IllegalStateException: boom"), lines[2])
    }

    @Test
    fun `lazy messages are not built and the file is not created when nothing passes`() {
        val file = dir.resolve("sub/none.log")
        Logger.open(file, LogLevel.INFO).use { logger ->
            logger.debug { error("must not be built") }
        }
        assertFalse(file.exists())
    }

    @Test
    fun `appends across loggers`() {
        val file = dir.resolve("append.log")
        repeat(2) { n -> Logger.open(file, LogLevel.DEBUG).use { it.info("run $n") } }
        assertEquals(2, file.readLines().size)
    }

    @Test
    fun `a broken file is reported once and does not throw`() {
        val failures = mutableListOf<Exception>()
        // a directory cannot be opened as a file
        Logger.open(dir, LogLevel.DEBUG) { failures += it }.use {
            it.info("a")
            it.info("b")
        }
        assertEquals(1, failures.size)
    }
}
