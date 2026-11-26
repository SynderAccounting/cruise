package com.synder.cruise.sources

import org.springframework.web.util.UriUtils

/**
 * The calls the API may be sent: a method and the path globs it may reach — `*` one segment, `**` any number of them.
 * Only GET and POST exist. A path with a `.` or `..` segment, or a segment holding a `/` or `\`, is never allowed,
 * whatever the globs say — each segment is judged decoded, so `..%2F..` or `%2e%2e` is no way around it.
 */
data class PathAllowList(
    val get: List<String>,
    val post: List<String>,
) {
    private val compiled: Map<String, List<Regex>> by lazy { mapOf("GET" to get.map(::glob), "POST" to post.map(::glob)) }

    fun permits(
        method: String,
        path: String,
    ): Boolean {
        if (path.split('/').any(::unsafe)) return false
        return compiled[method]?.any { it.matches(path) } == true
    }

    /** A segment that, decoded, steps out of where it is or splits into more than one — or does not decode at all. */
    private fun unsafe(segment: String): Boolean {
        val decoded = runCatching { UriUtils.decode(segment, Charsets.UTF_8) }.getOrNull() ?: return true
        return decoded == "." || decoded == ".." || '/' in decoded || '\\' in decoded
    }

    internal fun toJson(): Map<String, Any> = linkedMapOf("GET" to get, "POST" to post)

    private companion object {
        fun glob(pattern: String): Regex {
            val regex = StringBuilder()
            var index = 0
            while (index < pattern.length) {
                when {
                    pattern.startsWith("**", index) -> regex.append(".*").also { index += 2 }
                    pattern[index] == '*' -> regex.append("[^/]*").also { index++ }
                    else -> regex.append(Regex.escape(pattern[index].toString())).also { index++ }
                }
            }
            return Regex(regex.toString())
        }
    }
}
