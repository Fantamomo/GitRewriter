package com.fantamomo.git.rewriter.log

import com.fantamomo.git.rewriter.model.LogLevel
import com.fantamomo.git.rewriter.model.RewriteOptions
import com.fantamomo.git.rewriter.util.NoOpPath
import java.io.IOException
import java.nio.file.Path

/**
 * Writes log records of at least [level]. Records below [level] are dropped.
 * Close it when done, so buffered records reach the file.
 */
interface Logger : AutoCloseable {
    val level: LogLevel

    fun isEnabled(level: LogLevel): Boolean

    fun log(level: LogLevel, message: String, throwable: Throwable? = null)

    fun debug(message: String, throwable: Throwable? = null) = log(LogLevel.DEBUG, message, throwable)
    fun info(message: String, throwable: Throwable? = null) = log(LogLevel.INFO, message, throwable)
    fun warning(message: String, throwable: Throwable? = null) = log(LogLevel.WARNING, message, throwable)
    fun error(message: String, throwable: Throwable? = null) = log(LogLevel.ERROR, message, throwable)

    override fun close() {}

    /** Discards everything. Used when the log file is [NoOpPath]. */
    data object NoOp : Logger {
        override val level = LogLevel.ERROR
        override fun isEnabled(level: LogLevel) = false
        override fun log(level: LogLevel, message: String, throwable: Throwable?) {}
    }

    companion object {
        /**
         * The logger that [options] ask for: [NoOp] when the log file is [NoOpPath], otherwise a [FileLogger].
         * [onFailure] is told once if the file cannot be written; logging then stops.
         */
        fun open(options: RewriteOptions, onFailure: (IOException) -> Unit = FileLogger.PRINT_TO_STDERR): Logger =
            open(options.logFile, options.logLevel, onFailure)

        fun open(file: Path, level: LogLevel, onFailure: (IOException) -> Unit = FileLogger.PRINT_TO_STDERR): Logger =
            if (file == NoOpPath) NoOp else FileLogger(file, level, onFailure)
    }
}

// the message is only built when the level is enabled
inline fun Logger.log(level: LogLevel, throwable: Throwable? = null, message: () -> String) {
    if (isEnabled(level)) log(level, message(), throwable)
}

inline fun Logger.debug(throwable: Throwable? = null, message: () -> String) = log(LogLevel.DEBUG, throwable, message)
inline fun Logger.info(throwable: Throwable? = null, message: () -> String) = log(LogLevel.INFO, throwable, message)
inline fun Logger.warning(throwable: Throwable? = null, message: () -> String) = log(LogLevel.WARNING, throwable, message)
inline fun Logger.error(throwable: Throwable? = null, message: () -> String) = log(LogLevel.ERROR, throwable, message)
