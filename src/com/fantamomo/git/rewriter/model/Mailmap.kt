package com.fantamomo.git.rewriter.model

import org.eclipse.jgit.lib.PersonIdent as GitPersonIdent

@Suppress("SpellCheckingInspection")
data class Mailmap(val entries: List<Entry>) {

    data class Entry(
        val properName: String?,
        val properEmail: String?,
        val commitName: String?,
        val commitEmail: String
    ) {
        init {
            require(properName != null || properEmail != null) { "At least one of properName or properEmail must be specified" }
        }
    }

    private val byEmail = entries.groupBy { it.commitEmail.lowercase() }

    fun find(name: String, email: String): Entry? {
        val condidates = byEmail[email.lowercase()] ?: return null
        return condidates.lastOrNull { it.commitName.equals(name, ignoreCase = true) }
            ?: condidates.lastOrNull { it.commitName == null }
    }

    fun map(ident: GitPersonIdent): GitPersonIdent {
        val entry = find(ident.name, ident.emailAddress) ?: return ident
        val name = entry.properName ?: ident.name
        val email = entry.properEmail ?: ident.emailAddress
        if (name == ident.name && email == ident.emailAddress) return ident
        return GitPersonIdent(name, email, ident.whenAsInstant, ident.zoneId)
    }

    companion object {

        private val LINE_REGEX = Regex("""^([^<]*)<([^<>]*)>\s*(?:([^<]*)<([^<>]*)>)?\s*$""")

        fun parseLine(line: String) =
            parseInternal(line, null, throwIfInvalid = true)
                ?: error(/* should never happen*/"cannot parse line")

        fun parseLineOrNull(line: String): Entry? =
            parseInternal(line, null, throwIfInvalid = false)

        private fun parseInternal(text: String, index: Int?, throwIfInvalid: Boolean = true): Entry? {
            // unfortunately the contract does not work like we want it work for this method
//            contract { returnsNotNull() implies (throwIfInvalid) }

            fun error(message: String, lined: Boolean = false): Nothing? {
                if (throwIfInvalid) {
                    val error =
                        if (index != null) "line ${index + 1}: $message" else if (lined) "line $message" else message
                    throw IllegalArgumentException(error)
                }
                return null
            }

//            if (text.isEmpty()) return error("cannot be empty", true)
//            if (text.isBlank()) return error("cannot be blank", true)

            val line = text.substringBefore('#').trim()
            if (line.isEmpty()) return error("cannot be empty", true)
            if (line.isBlank()) return error("cannot be blank", true)

            val match = LINE_REGEX.matchEntire(line) ?: return error("expected 'Name <email>', got '$text'")
            val [first, firstEmail, second, secondEmail] = match.destructured
            return if (match.groups[4] == null) {
                if (first.isNotBlank()) return error("'$text' maps an e-mail to nothing, give a proper name")
                Entry(first.trim(), null, null, firstEmail.trim())
            } else {
                Entry(
                    first.trim().ifEmpty { null },
                    firstEmail.trim().ifEmpty { null },
                    second.trim().ifEmpty { null },
                    secondEmail.trim()
                )
            }
        }

        fun parse(text: String) = parse(text.lineSequence())

        fun parse(lines: List<String>) = Mailmap(lines.mapNotNull { parseLineOrNull(it) })

        fun parse(lines: Sequence<String>) = Mailmap(lines.mapNotNull { parseLineOrNull(it) }.toList())
    }
}