package com.fantamomo.git.rewriter.engine.config

// invalid command line or config; [message] is meant for the user
open class ConfigParseException(message: String, cause: Throwable? = null) : Exception(message, cause)

data class ConfigIssue(val line: Int?, val path: String, val message: String) {
    override fun toString(): String {
        val where = listOfNotNull(line?.let { "line $it" }, path.ifEmpty { null }).joinToString(", ")
        return if (where.isEmpty()) message else "$where: $message"
    }
}

class ConfigFileException(val file: String, val issues: List<ConfigIssue>) : ConfigParseException(
    "invalid config file '$file':\n" + issues.joinToString("\n") { "  $it" }
)
