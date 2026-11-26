package com.synder.cruise.integration.jira

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.integration.CredentialResolver
import com.synder.cruise.integration.noAtlassian
import com.synder.cruise.integration.unguardedHttp
import com.synder.cruise.sources.canonicalSourceSettings
import java.time.Instant
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.Mockito

/** What the source collector reads from Jira that no prompt did: every comment, page after page, and when an issue changed. */
class JiraClientCollectorReadsTest {
    private val mapper = ObjectMapper()
    private val client = JiraClient(Mockito.mock(CredentialResolver::class.java), mapper, unguardedHttp(), canonicalSourceSettings(), noAtlassian())

    private fun page(
        from: Int,
        count: Int,
        total: Int,
    ): JsonNode {
        val comments = (from until from + count).joinToString(",") { """{"id":"$it"}""" }
        return mapper.readTree("""{"startAt":$from,"total":$total,"comments":[$comments]}""")
    }

    @Test
    fun `every comment is read, page after page, in order`() {
        val asked = mutableListOf<Int>()

        val all =
            client.pagedComments { startAt ->
                asked += startAt
                page(startAt, minOf(100, 237 - startAt), total = 237)
            }

        assertThat(asked).containsExactly(0, 100, 200)
        assertThat(all.map { it["id"].asText().toInt() }).isEqualTo((0 until 237).toList())
    }

    @Test
    fun `an empty page ends the reading, whatever the total says`() {
        val all = client.pagedComments { startAt -> if (startAt == 0) page(0, 3, total = 50) else page(startAt, 0, total = 50) }

        assertThat(all).hasSize(3)
    }

    @Test
    fun `when an issue changed is read from its updated field`() {
        val node = mapper.readTree("""{"fields":{"updated":"2026-10-14T17:03:10.123+0000"}}""")

        assertThat(client.updatedOf(node)).isEqualTo(Instant.parse("2026-10-14T17:03:10.123Z"))
        assertThat(client.updatedOf(mapper.readTree("""{"fields":{}}"""))).isNull()
    }
}
