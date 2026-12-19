package com.fantamomo.git.rewriter.model

import java.time.Instant

data class RewriteScope(
    val range: CommitRange? = null,
    val time: TimeRange? = null,
    val matcher: GroupMatcher<CommitMatcher> = GroupMatcher.Any,
) {
    data class CommitRange(val from: String?, val to: String?) {
        init {
            require(from != null || to != null) { "a range needs at least one end" }
        }
    }

    /** Committer date between [since] and [until] (both inclusive). Null means open. */
    data class TimeRange(val since: Instant?, val until: Instant?) {
        init {
            require(since != null || until != null) { "a time range needs at least one end" }
            require(since == null || until == null || !since.isAfter(until)) { "since must not be after until" }
        }
    }

    companion object {
        /** Every commit of the input. */
        val ALL = RewriteScope()
    }
}
