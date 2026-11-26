package com.synder.cruise.integration.jira

import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.integration.CredentialResolver
import com.synder.cruise.integration.noAtlassian
import com.synder.cruise.integration.unguardedHttp
import com.synder.cruise.sources.canonicalSourceSettings
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mockito.Mockito

class JiraClientParseCommentsTest {
    private val mapper = ObjectMapper()
    private val client = JiraClient(Mockito.mock(CredentialResolver::class.java), mapper, unguardedHttp(), canonicalSourceSettings(), noAtlassian())

    @Test
    fun `parseComments extracts author, timestamp and ADF text in chronological order`() {
        // Jira returns newest first (orderBy=-created); parseComments must reverse to oldest-first.
        val json =
            mapper.readTree(
                """
                {"comments":[
                  {"author":{"displayName":"Jane QA"},"created":"2026-07-14T19:10:00.000+0000",
                   "body":{"content":[{"content":[{"text":"also happens on Safari"}]}]}},
                  {"author":{"displayName":"Jane QA"},"created":"2026-07-14T18:02:00.000+0000",
                   "body":{"content":[{"content":[{"text":"link is still not visible"}]}]}}
                ]}
                """,
            )

        val comments = client.parseComments(json)

        assertEquals(2, comments.size)
        assertEquals("link is still not visible", comments[0].text)
        assertEquals("also happens on Safari", comments[1].text)
        assertEquals("Jane QA", comments[0].author)
        assertNotNull(comments[0].created)
    }

    @Test
    fun `parseComments extracts text from list-style ADF comments`() {
        val json =
            mapper.readTree(
                """
                {"comments":[
                  {"author":{"displayName":"QA"},"body":{"type":"doc","content":[
                    {"type":"orderedList","content":[
                      {"type":"listItem","content":[
                        {"type":"paragraph","content":[{"type":"text","text":"open the export page"}]}
                      ]}
                    ]}
                  ]}}
                ]}
                """,
            )

        val comments = client.parseComments(json)

        assertEquals(1, comments.size)
        assertTrue(comments[0].text.contains("open the export page"))
    }

    @Test
    fun `parseComments drops blank comments and survives missing fields`() {
        val json =
            mapper.readTree(
                """
                {"comments":[
                  {"body":{"content":[{"content":[{"text":""}]}]}},
                  {"author":{"displayName":"Bob"},"body":{"content":[{"content":[{"text":"real one"}]}]}}
                ]}
                """,
            )

        val comments = client.parseComments(json)

        assertEquals(1, comments.size)
        assertEquals("real one", comments[0].text)
        assertEquals(null, comments[0].created)
    }

    // ── Web links ────────────────────────────────────────────────────────────────
    // Jira's remote issue links: a resource of their own, beside Key details and Attachments, which the
    // issue payload never mentions. A design is as often attached this way as pasted into the body.

    @Test
    fun `remote links yield their url and title`() {
        val json =
            mapper.readTree(
                """[{"id":10001,"object":{"url":"https://www.figma.com/design/K/Checkout?node-id=1-23","title":"Checkout mock"}}]""",
            )

        val links = client.parseRemoteLinks(json)

        assertEquals(1, links.size)
        assertEquals("https://www.figma.com/design/K/Checkout?node-id=1-23", links[0].url)
        assertEquals("Checkout mock", links[0].title)
    }

    @Test
    fun `a link with no url is dropped rather than carried as a blank`() {
        val json = mapper.readTree("""[{"id":1,"object":{"title":"no address"}},{"id":2,"object":{"url":"https://x/y"}}]""")

        val links = client.parseRemoteLinks(json)

        assertEquals(1, links.size)
        assertEquals("https://x/y", links[0].url)
        assertNull(links[0].title)
    }

    @Test
    fun `an issue with no web links reads as none`() {
        assertTrue(client.parseRemoteLinks(mapper.readTree("[]")).isEmpty())
        assertTrue(client.parseRemoteLinks(mapper.readTree("{}")).isEmpty())
    }

    @Test
    fun `a posted comment's id and Jira's own created time are read back`() {
        val json =
            mapper.readTree(
                """{"id":"10042","created":"2026-10-02T09:00:00.000+0000","author":{"displayName":"Cruise"},"body":{"type":"doc","content":[]}}""",
            )

        val posted = client.parsePostedComment(json)

        assertEquals("10042", posted.id)
        assertNotNull(posted.created)
        assertEquals(java.time.Instant.parse("2026-10-02T09:00:00Z"), posted.created)
    }

    @Test
    fun `a posted comment missing both fields reads as unknown`() {
        val posted = client.parsePostedComment(mapper.readTree("""{"self":"https://x/rest/api/3/issue/1/comment/1"}"""))

        assertNull(posted.id)
        assertNull(posted.created)
    }
}
