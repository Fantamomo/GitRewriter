package com.fantamomo.git.rewriter.model

data class PersonIdent(val name: String, val email: String) {
    override fun toString() = "$name <$email>"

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
