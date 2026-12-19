package com.fantamomo.git.rewriter.model

sealed interface RewriteTarget {
    data object Repository : RewriteTarget

    data class Branch(val name: String) : RewriteTarget

    data class Commit(val hash: String) : RewriteTarget


}