package com.fantamomo.git.rewriter.model

enum class LogLevel {
    DEBUG,
    INFO,
    WARNING,
    ERROR;

    companion object {
        fun parse(id: String): LogLevel = LogLevel.entries.find { it.name.equals(id, ignoreCase = true) }
            ?: throw IllegalArgumentException("unknown log level '$id': use ${entries.joinToString { it.name.lowercase() }}")
    }
}