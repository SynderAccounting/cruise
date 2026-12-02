package com.synder.cruise.skills.service

/**
 * What of a repository a plugin's source asks for besides its default branch: a branch or tag ([Ref]) or one commit
 * ([Commit]); with both, the commit wins. Each is checked before git is handed it: a name git would take for an option, or
 * one no ref can have, is no pin.
 */
sealed interface GitPin {
    /** How a plugin's source is shown: "at v1.2", "at commit 0123abc". */
    val words: String

    data class Ref(
        val name: String,
    ) : GitPin {
        override val words: String get() = "at $name"
    }

    data class Commit(
        val id: String,
    ) : GitPin {
        override val words: String get() = "at commit ${id.take(SHORT)}"
    }

    companion object {
        private const val SHORT = 7

        /** A branch or tag name: no option, no `..`, no empty part, no `.lock` end. */
        private val REF = Regex("""^(?!-)(?!.*\.\.)(?!.*//)(?!.*\.lock$)(?!.*/$)[A-Za-z0-9._/-]{1,200}$""")

        /**
         * The pin [ref] and [sha] name — the commit when both are given — or null for neither; throws [IllegalArgumentException]
         * for one that is no pin.
         */
        fun of(
            ref: String?,
            sha: String?,
        ): GitPin? {
            if (sha != null) {
                require(RepositoryGit.COMMIT.matches(sha)) { "its sha is no commit's id" }
                return Commit(sha)
            }
            if (ref == null) return null
            require(REF.matches(ref)) { "its ref is no branch or tag name" }
            return Ref(ref)
        }
    }
}
