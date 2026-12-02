package com.synder.cruise.skills.service

import org.yaml.snakeyaml.LoaderOptions
import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.constructor.SafeConstructor
import org.yaml.snakeyaml.error.YAMLException

/**
 * What a `SKILL.md`'s front matter — the YAML between the `---` line it starts with and the next one — says of its skill:
 * the [name] a session invokes it by and the [description] that tells a session when to use it. Either is null when the
 * file says none, or says it as something other than text. Read with SnakeYAML's safe constructor: a tag never builds an
 * object, and an alias never expands into more than a small document holds.
 */
data class SkillFrontMatter(
    val name: String?,
    val description: String?,
) {
    companion object {
        private const val FENCE = "---"

        /** What some editors put before a file's first line. */
        private val BYTE_ORDER_MARK = Char(0xFEFF).toString()

        /** The most of a front matter read: no skill's name and description come near it. */
        private const val MAX_CODE_POINTS = 256 * 1024

        private const val MAX_ALIASES = 20

        /** [text]'s front matter; both null when it has none. Throws [IllegalArgumentException] saying why it cannot be read. */
        fun of(text: String): SkillFrontMatter {
            val lines = text.removePrefix(BYTE_ORDER_MARK).lines().map { it.removeSuffix("\r") }
            if (lines.firstOrNull()?.trimEnd() != FENCE) return SkillFrontMatter(null, null)
            val end = lines.drop(1).indexOfFirst { it.trimEnd() == FENCE }
            require(end >= 0) { "SKILL.md's front matter has no closing --- line" }
            val values = parse(lines.subList(1, end + 1).joinToString("\n"))
            return SkillFrontMatter(textOf(values["name"]), textOf(values["description"]))
        }

        private fun parse(yaml: String): Map<*, *> {
            val options =
                LoaderOptions().apply {
                    codePointLimit = MAX_CODE_POINTS
                    maxAliasesForCollections = MAX_ALIASES
                    isAllowDuplicateKeys = false
                }
            val loaded =
                try {
                    Yaml(SafeConstructor(options)).load<Any?>(yaml)
                } catch (e: YAMLException) {
                    throw IllegalArgumentException("SKILL.md's front matter is not valid YAML: ${firstLine(e.message)}", e)
                }
            return when (loaded) {
                null -> emptyMap<Any, Any>()
                is Map<*, *> -> loaded
                else -> throw IllegalArgumentException("SKILL.md's front matter is not a set of keys and values")
            }
        }

        /** A scalar's text, trimmed; null for a blank one and for a list or a map. */
        private fun textOf(value: Any?): String? =
            when (value) {
                is String, is Number, is Boolean -> value.toString().trim().takeIf { it.isNotEmpty() }
                else -> null
            }

        private fun firstLine(message: String?): String =
            message
                ?.lineSequence()
                ?.firstOrNull()
                ?.trim()
                .orEmpty()
                .ifEmpty { "unreadable" }
    }
}
