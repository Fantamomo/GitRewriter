package com.fantamomo.git.rewriter.model

/** Result of parsing the command line. */
sealed interface ParsedConfig {
    /** `--help` was given. */
    data object Help : ParsedConfig

    data class Run(val plan: RewritePlan) : ParsedConfig
}
