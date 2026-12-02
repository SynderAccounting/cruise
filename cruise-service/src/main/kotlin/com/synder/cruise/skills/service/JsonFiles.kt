package com.synder.cruise.skills.service

import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import tools.jackson.core.JacksonException
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper

/**
 * The small JSON files of a fetched source — a plugin marketplace's list, a plugin's manifest, its MCP servers — each read
 * whole, [MAX_BYTES] at most, from inside the source and through no link ([ManifestPaths]), and the values read from them.
 */
object JsonFiles {
    /** The largest such file read: a marketplace of many plugins stays far below it. */
    const val MAX_BYTES: Long = 1024L * 1024

    private const val MAX_TEXT = 1536
    private val CONTROL = Regex("[\\p{Cc}&&[^\\t\\n\\r]]")
    private val mapper = JsonMapper()

    /**
     * The JSON at [relative] inside [root]; null when there is no such plain file. Throws [CollectionProblem] for one larger
     * than [MAX_BYTES], or one that is no JSON.
     */
    fun read(
        root: Path,
        relative: String,
    ): JsonNode? {
        val file = ManifestPaths.fileIn(root, relative) ?: return null
        try {
            val size = Files.size(file)
            if (size > MAX_BYTES) {
                throw CollectionProblem(
                    "$relative is larger than ${SkillArchive.sizeText(MAX_BYTES)}: such a file is ${SkillArchive.sizeText(MAX_BYTES)} at most",
                )
            }
            return mapper.readTree(Files.readAllBytes(file))
        } catch (e: JacksonException) {
            throw CollectionProblem("$relative is not JSON that can be read", e)
        } catch (e: IOException) {
            throw CollectionProblem("$relative could not be read", e)
        }
    }

    /**
     * [node]'s text when it is a string — trimmed, its control characters but line breaks and tabs dropped, [max] characters
     * at most — else null; null when blank too.
     */
    fun text(
        node: JsonNode?,
        max: Int = MAX_TEXT,
    ): String? =
        node
            ?.takeIf { it.isString }
            ?.stringValue()
            ?.replace(CONTROL, "")
            ?.trim()
            ?.take(max)
            ?.takeIf { it.isNotEmpty() }

    /** [node] as strings: itself when it is one, an array's strings when it is an array; none otherwise. */
    fun texts(node: JsonNode?): List<String> =
        when {
            node == null -> emptyList()
            node.isString -> listOf(node.stringValue())
            node.isArray -> node.values().filter { it.isString }.map { it.stringValue() }
            else -> emptyList()
        }

    /** Whether [node] holds something: a non-blank string, or a non-empty array or object. */
    fun given(node: JsonNode?): Boolean =
        when {
            node == null || node.isNull || node.isMissingNode -> false
            node.isString -> node.stringValue().isNotBlank()
            node.isArray || node.isObject -> node.size() > 0
            else -> true
        }
}
