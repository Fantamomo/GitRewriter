package com.fantamomo.git.rewriter.model

sealed interface GroupMatcher<out T : Matcher> {
    data object Any : GroupMatcher<Nothing>
    data object None : GroupMatcher<Nothing>

    data class AnyOf<out T : Matcher>(val matchers: List<T>) : GroupMatcher<T> {
        init {
            require(matchers.isNotEmpty()) { "Matchers must not be empty" }
        }
    }

    data class AllOf<out T : Matcher>(val matchers: List<T>) : GroupMatcher<T> {
        init {
            require(matchers.isNotEmpty()) { "Matchers must not be empty" }
        }
    }

    data class NoneOf<out T : Matcher>(val matchers: List<T>) : GroupMatcher<T> {
        init {
            require(matchers.isNotEmpty()) { "Matchers must not be empty" }
        }
    }

    data class AtLeast<out T : Matcher>(val matchers: List<T>, val count: Int) : GroupMatcher<T> {
        init {
            require(count > 0) { "Count must be greater than 0" }
            require(matchers.isNotEmpty()) { "Matchers must not be empty" }
            require(count <= matchers.size) { "Count must be less than or equal to the number of matchers" }
        }
    }

    data class AtMost<out T : Matcher>(val matchers: List<T>, val count: Int) : GroupMatcher<T> {
        init {
            require(count > 0) { "Count must be greater than 0" }
            require(matchers.isNotEmpty()) { "Matchers must not be empty" }
        }
    }

    data class Exactly<out T : Matcher>(val matchers: List<T>, val count: Int) : GroupMatcher<T> {
        init {
            require(count > 0) { "Count must be greater than 0" }
            require(matchers.isNotEmpty()) { "Matchers must not be empty" }
            require(count <= matchers.size) { "Count must be less than or equal to the number of matchers" }
        }
    }
}

fun GroupMatcher<CommitMatcher>.matches(context: CommitContext): Boolean {
    return when (this) {
        GroupMatcher.Any -> true
        GroupMatcher.None -> false
        is GroupMatcher.NoneOf -> matchers.none { it.matches(context) }
        is GroupMatcher.AnyOf -> matchers.any { it.matches(context) }
        is GroupMatcher.AllOf -> matchers.all { it.matches(context) }
        is GroupMatcher.AtLeast -> matchers.count { it.matches(context) } >= count
        is GroupMatcher.AtMost -> matchers.count { it.matches(context) } <= count
        is GroupMatcher.Exactly -> matchers.count { it.matches(context) } == count
    }
}