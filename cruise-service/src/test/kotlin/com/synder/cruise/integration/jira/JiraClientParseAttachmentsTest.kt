package com.synder.cruise.integration.jira

import com.fasterxml.jackson.databind.ObjectMapper
import com.synder.cruise.integration.CredentialResolver
import com.synder.cruise.integration.noAtlassian
import com.synder.cruise.integration.unguardedHttp
import com.synder.cruise.sources.ExampleSources
import com.synder.cruise.sources.SourceSettingKeys
import com.synder.cruise.sources.canonicalSourceSettings
import com.synder.cruise.sources.sourceSettingsOf
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.mockito.Mockito

class JiraClientParseAttachmentsTest {
    private val mapper = ObjectMapper()
    private val client = JiraClient(Mockito.mock(CredentialResolver::class.java), mapper, unguardedHttp(), canonicalSourceSettings(), noAtlassian())

    @Test
    fun `parseImageAttachments keeps only reasonably-sized images`() {
        val json =
            mapper.readTree(
                """
                {"fields":{"attachment":[
                  {"filename":"shot.png","mimeType":"image/png","size":1024,"content":"https://x/att/1"},
                  {"filename":"video.mp4","mimeType":"video/mp4","size":1024,"content":"https://x/att/2"},
                  {"filename":"huge.png","mimeType":"image/png","size":99999999,"content":"https://x/att/3"},
                  {"filename":"no-url.png","mimeType":"image/png","size":10}
                ]}}
                """,
            )

        val atts = client.parseImageAttachments(json)

        assertEquals(1, atts.size)
        assertEquals("shot.png", atts[0].filename)
        assertEquals("https://x/att/1", atts[0].contentUrl)
    }

    @Test
    fun `parseImageAttachments caps the number of files at 10`() {
        val items =
            (1..15).joinToString(",") {
                """{"filename":"s$it.png","mimeType":"image/png","size":10,"content":"https://x/att/$it"}"""
            }
        val json = mapper.readTree("""{"fields":{"attachment":[$items]}}""")

        assertEquals(10, client.parseImageAttachments(json).size)
    }

    @Test
    fun `how many images are read, and how large, is Settings - Sources' to say`() {
        val section = ExampleSources.values.getValue(SourceSettingKeys.JIRA)
        val twoSmall = section.replace("\"maxCount\":10", "\"maxCount\":2").replace("\"maxBytes\":10485760", "\"maxBytes\":100")
        val client =
            JiraClient(
                Mockito.mock(CredentialResolver::class.java),
                mapper,
                unguardedHttp(),
                sourceSettingsOf(ExampleSources.values + (SourceSettingKeys.JIRA to twoSmall)),
                noAtlassian(),
            )
        val items =
            (1..5).joinToString(",") { size ->
                """{"filename":"s$size.png","mimeType":"image/png","size":${size * 50},"content":"https://x/att/$size"}"""
            }

        val read = client.parseImageAttachments(mapper.readTree("""{"fields":{"attachment":[$items]}}"""))

        assertEquals(listOf("s1.png", "s2.png"), read.map { it.filename })
    }

    @Test
    fun `attachmentDownloadUrl appends redirect=false`() {
        assertEquals(
            "https://x.atlassian.net/rest/api/3/attachment/content/10001?redirect=false",
            client.attachmentDownloadUrl("https://x.atlassian.net/rest/api/3/attachment/content/10001"),
        )
    }

    @Test
    fun `attachmentDownloadUrl appends with ampersand when a query string exists`() {
        assertEquals(
            "https://x/att/1?foo=1&redirect=false",
            client.attachmentDownloadUrl("https://x/att/1?foo=1"),
        )
    }
}
