package com.fantamomo.git.rewriter.model

import java.nio.file.Path

data class RewriteInput(
    val repository: Path,
    val selection: Selection = Selection.AllRefs,
) {
    sealed interface Selection {
        data object AllRefs : Selection

        data class Branches(val names: List<String>) : Selection {
            init {
                require(names.isNotEmpty()) { "at least one branch is required" }
            }
        }

        data class UpTo(val revision: String) : Selection
    }
}
