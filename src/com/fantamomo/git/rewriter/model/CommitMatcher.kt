package com.fantamomo.git.rewriter.model

sealed interface CommitMatcher : Matcher {
    // author name or e-mail matches [pattern]
    data class Author(val pattern: Regex) : CommitMatcher

    // committer name or e-mail matches [pattern]
    data class Committer(val pattern: Regex) : CommitMatcher

    // full commit message matches [pattern] (anywhere in the message)
    data class Message(val pattern: Regex) : CommitMatcher

    // commit changes at least one file matching the glob [glob]
    data class Path(val glob: String) : CommitMatcher

    // commit id starts with [prefix]
    data class Hash(val prefix: String) : CommitMatcher
}
