package com.fantamomo.git.rewriter.model

import java.nio.file.Path

/** Result of parsing the command line: what the program should do. */
sealed interface ParsedConfig {
    /** `--help` or `help` was given. */
    data object Help : ParsedConfig

    /** `run` (the default command): rewrite according to [plan]. */
    data class Run(val plan: RewritePlan) : ParsedConfig

    /** `validate <file>...`: one report per config file. */
    data class Validate(val reports: List<ValidationReport>) : ParsedConfig {
        val valid: Boolean get() = reports.all { it.valid }
    }

    /**
     * `export`: [content] is the configuration as YAML or as arguments, to be written to [file]
     * (standard output if null). [complete] is false when it has no rules and so needs combining with more.
     */
    data class Export(val content: String, val file: Path?, val overwrite: Boolean, val complete: Boolean) : ParsedConfig
}

/** The outcome of validating one config file. [problems] is empty when it is valid. */
data class ValidationReport(val file: String, val problems: List<String>, val complete: Boolean) {
    val valid: Boolean get() = problems.isEmpty()
}
