package com.fantamomo.git.rewriter.model

import org.eclipse.jgit.lib.PersonIdent as GitPersonIdent

data class PersonIdent(val name: String, val email: String) {
    override fun toString() = "$name <$email>"

    fun toGitPersonIdent(): GitPersonIdent = GitPersonIdent(name, email)

    fun toGitPersonIdent(original: GitPersonIdent): GitPersonIdent = GitPersonIdent(name, email, original.whenAsInstant, original.zoneId)

    companion object {
        private val FORMAT = Regex("""^\s*(.*?)\s*<([^<>]*)>\s*$""")

        fun parse(value: String): PersonIdent {
            val match = requireNotNull(FORMAT.matchEntire(value)) {
                "expected 'Name <email>' but got '$value'"
            }
            val [name, email] = match.destructured
            require(name.isNotEmpty()) { "name must not be empty in '$value'" }
            return PersonIdent(name, email)
        }
    }
}
