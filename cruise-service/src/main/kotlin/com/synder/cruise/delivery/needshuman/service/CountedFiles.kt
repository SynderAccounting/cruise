package com.synder.cruise.delivery.needshuman.service

import com.synder.cruise.delivery.config.DeliverySettingKeys

/**
 * The files of a pull request the growth guard counts: all but those the project's patterns leave out
 * ([DeliverySettingKeys.PR_GROWTH_UNCOUNTED_PATHS]) — lock files, generated code, migrations: whatever grows with a change
 * rather than with its scope. A pattern is a file's name, `*` standing for any run of characters within it — `go.sum`,
 * `*.lock` — and leaves such files out in every folder; one that ends in `/` is a folder — `migrations/`, `db/changelog/`
 * — and leaves out everything in such a folder, at any depth; a leading `/` ties a pattern to the repository's root. Case
 * does not matter. A pattern the setting would refuse ([problemWith]) leaves nothing out; with no patterns every file counts.
 */
class CountedFiles(
    patterns: List<String>,
) {
    private val leftOut = patterns.filter { problemWith(it) == null }.map(::regexOf)

    /** [files] but those left out, each once, in order. */
    fun of(files: List<String>): List<String> = files.filterNot(::isLeftOut).distinct().sorted()

    fun isLeftOut(path: String): Boolean = path.trimStart('/').let { relative -> leftOut.any { it.matches(relative) } }

    companion object {
        const val MAX_PATTERNS = 100
        const val MAX_LENGTH = 200

        /** Why [pattern] could not work, to follow it in quotes; null when it can. */
        fun problemWith(pattern: String): String? {
            val trimmed = pattern.trim()
            return when {
                trimmed.isEmpty() -> "is an empty pattern"
                trimmed.length > MAX_LENGTH -> "is longer than $MAX_LENGTH characters"
                "**" in trimmed -> "needs no **: a pattern matches in every folder already"
                trimmed.all { it == '*' || it == '/' } -> "would leave every file out, and the growth check with them"
                else -> null
            }
        }

        private fun regexOf(pattern: String): Regex {
            val trimmed = pattern.trim()
            val path = trimmed.removePrefix("/")
            val glob = path.removeSuffix("/").split('*').joinToString("[^/]*") { Regex.escape(it) }
            val anyFolder = if (trimmed.startsWith("/")) "" else "(?:.*/)?"
            val inside = if (path.endsWith("/")) "/.*" else ""
            return Regex(anyFolder + glob + inside, RegexOption.IGNORE_CASE)
        }
    }
}
