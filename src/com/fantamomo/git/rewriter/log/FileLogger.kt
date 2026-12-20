package com.fantamomo.git.rewriter.log

import com.fantamomo.git.rewriter.model.LogLevel
import java.io.BufferedWriter
import java.io.IOException
import java.io.PrintWriter
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import kotlin.io.path.bufferedWriter
import kotlin.io.path.createDirectories

/**
 * Appends records to [file]. The file is only created with the first record that passes [level],
 * so a run that logs nothing leaves no empty file behind. Safe to use from several threads.
 *
 * A record looks like `2026-12-20 14:03:07.123 INFO    message`, followed by the stack trace if one is given.
 */
class FileLogger(
    val file: Path,
    override val level: LogLevel,
    private val onFailure: (IOException) -> Unit = PRINT_TO_STDERR,
) : Logger {
    private val lock = Any()
    private var writer: BufferedWriter? = null
    private var failed = false
    private var closed = false

    override fun isEnabled(level: LogLevel) = level >= this.level

    override fun log(level: LogLevel, message: String, throwable: Throwable?) {
        if (!isEnabled(level)) return
        val record = format(level, message, throwable)
        synchronized(lock) {
            val out = writer() ?: return
            try {
                out.write(record)
                out.flush()
            } catch (e: IOException) {
                fail(e)
            }
        }
    }

    override fun close() = synchronized(lock) {
        closed = true
        try {
            writer?.close()
        } catch (e: IOException) {
            fail(e)
        }
        writer = null
    }

    private fun writer(): BufferedWriter? {
        if (failed || closed) return null
        writer?.let { return it }
        return try {
            file.toAbsolutePath().parent?.createDirectories()
            file.bufferedWriter(Charsets.UTF_8, options = arrayOf(StandardOpenOption.CREATE, StandardOpenOption.APPEND, StandardOpenOption.WRITE))
                .also { writer = it }
        } catch (e: IOException) {
            fail(e)
            null
        }
    }

    // report once, then stop logging: a broken log file must not break the rewrite
    private fun fail(e: IOException) {
        if (failed) return
        failed = true
        try {
            writer?.close()
        } catch (_: IOException) {
        }
        writer = null
        onFailure(e)
    }

    private fun format(level: LogLevel, message: String, throwable: Throwable?): String = buildString {
        append(TIME.format(LocalDateTime.now())).append(' ')
        append(level.name.padEnd(LEVEL_WIDTH)).append(' ')
        append(message)
        append(System.lineSeparator())
        if (throwable != null) {
            val trace = java.io.StringWriter()
            PrintWriter(trace).use(throwable::printStackTrace)
            append(trace)
        }
    }

    override fun toString() = "FileLogger($file, $level)"

    companion object {
        private val TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS")
        private val LEVEL_WIDTH = LogLevel.entries.maxOf { it.name.length }

        val PRINT_TO_STDERR: (IOException) -> Unit = {
            System.err.println("warning: logging stopped, cannot write the log file: ${it.message}")
        }
    }
}
