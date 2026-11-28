package com.synder.cruise.delivery.domain

import com.fasterxml.jackson.core.type.TypeReference
import com.fasterxml.jackson.databind.ObjectMapper
import java.time.Instant

/**
 * The `answer_comments` column: a JSON array of plain maps. Written and read without a Kotlin module on
 * purpose — Boot 4's web stack is on Jackson 3 and the Jackson 2 Kotlin module is not wired in, so binding a
 * data class here would be the kind of silent failure that already bit once.
 */
object QaClarificationComments {
    private val mapper = ObjectMapper()
    private val listOfMaps = object : TypeReference<List<Map<String, String?>>>() {}

    fun encode(comments: List<QaClarificationComment>): String =
        mapper.writeValueAsString(
            comments.map { mapOf("author" to it.author, "created" to it.created?.toString(), "text" to it.text) },
        )

    fun decode(json: String?): List<QaClarificationComment> {
        if (json.isNullOrBlank()) return emptyList()
        val maps = runCatching { mapper.readValue(json, listOfMaps) }.getOrDefault(emptyList())
        return maps.map {
            QaClarificationComment(
                author = it["author"],
                created = it["created"]?.let { s -> runCatching { Instant.parse(s) }.getOrNull() },
                text = it["text"] ?: "",
            )
        }
    }
}
