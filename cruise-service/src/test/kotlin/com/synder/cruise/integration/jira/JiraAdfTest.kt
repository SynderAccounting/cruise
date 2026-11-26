package com.synder.cruise.integration.jira

import com.fasterxml.jackson.databind.ObjectMapper
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class JiraAdfTest {
    private val mapper = ObjectMapper()

    @Suppress("UNCHECKED_CAST")
    private fun content(doc: Map<String, Any>) = doc["content"] as List<Map<String, Any>>

    @Test
    fun `blank lines split into separate paragraphs`() {
        val doc = JiraClient.adfDocMultiline("para one\n\npara two")
        val paras = content(doc)
        assertEquals(2, paras.size)
        assertEquals("paragraph", paras[0]["type"])
    }

    @Test
    fun `single newline becomes a hardBreak inside one paragraph`() {
        val doc = JiraClient.adfDocMultiline("line a\nline b")
        val paras = content(doc)
        assertEquals(1, paras.size)
        @Suppress("UNCHECKED_CAST")
        val inner = paras[0]["content"] as List<Map<String, Any>>
        assertEquals(listOf("text", "hardBreak", "text"), inner.map { it["type"] })
    }

    @Test
    fun `blank text yields a doc with one empty paragraph`() {
        val doc = JiraClient.adfDocMultiline("   ")
        assertEquals(1, content(doc).size)
        assertEquals("paragraph", content(doc)[0]["type"])
    }

    // ── Links ────────────────────────────────────────────────────────────────────
    // A design linked in a ticket has to survive flattening, or the portal reports a ticket with no
    // design when the design is right there.

    @Test
    fun `a smart link keeps its URL — it has no text of its own`() {
        // What Jira makes of a pasted URL. Before, this flattened to nothing at all.
        val adf =
            mapper.readTree(
                """{"type":"doc","content":[{"type":"paragraph","content":[
                   {"type":"inlineCard","attrs":{"url":"https://www.figma.com/design/AbCdEf123456/Checkout?node-id=1-23"}}]}]}""",
            )

        assertThat(JiraClient.extractAdfText(adf)).contains("figma.com/design/AbCdEf123456/Checkout?node-id=1-23")
    }

    @Test
    fun `a hyperlink keeps both its words and where it points`() {
        val adf =
            mapper.readTree(
                """{"type":"doc","content":[{"type":"paragraph","content":[
                   {"type":"text","text":"the mock","marks":[{"type":"link","attrs":{"href":"https://www.figma.com/design/K/Checkout"}}]}]}]}""",
            )

        val text = JiraClient.extractAdfText(adf)

        assertThat(text).contains("the mock")
        assertThat(text).contains("https://www.figma.com/design/K/Checkout")
    }

    @Test
    fun `a link whose label is its own URL is not repeated`() {
        val adf =
            mapper.readTree(
                """{"type":"doc","content":[{"type":"paragraph","content":[
                   {"type":"text","text":"https://example.com/x","marks":[{"type":"link","attrs":{"href":"https://example.com/x"}}]}]}]}""",
            )

        assertThat(JiraClient.extractAdfText(adf).trim()).isEqualTo("https://example.com/x")
    }

    @Test
    fun `a block card is a link too`() {
        val adf =
            mapper.readTree("""{"type":"doc","content":[{"type":"blockCard","attrs":{"url":"https://www.figma.com/file/K/Design"}}]}""")

        assertThat(JiraClient.extractAdfText(adf)).contains("https://www.figma.com/file/K/Design")
    }

    // ── Mentions ─────────────────────────────────────────────────────────────────

    @Test
    fun `a mention doc opens with the mention node and keeps the text after it`() {
        val doc = JiraClient.adfMentionDoc("QA agent asks: which tenant?", "acc-123")

        val paras = content(doc)
        assertEquals(1, paras.size)
        @Suppress("UNCHECKED_CAST")
        val inner = paras[0]["content"] as List<Map<String, Any>>
        assertEquals(listOf("mention", "text"), inner.map { it["type"] })
        @Suppress("UNCHECKED_CAST")
        assertEquals("acc-123", (inner[0]["attrs"] as Map<String, Any>)["id"])
        assertEquals(" QA agent asks: which tenant?", inner[1]["text"])
    }

    @Test
    fun `no account id means a plain paragraph`() {
        assertEquals(JiraClient.adfDoc("hello"), JiraClient.adfMentionDoc("hello", null))
        assertEquals(JiraClient.adfDoc("hello"), JiraClient.adfMentionDoc("hello", "  "))
    }

    @Test
    fun `an account id is read off a user node and nothing else`() {
        assertThat(
            JiraClient.parseAccountId(mapper.readTree("""{"accountId":"5b10a2844c20165700ede21g","displayName":"Jane"}""")),
        ).isEqualTo("5b10a2844c20165700ede21g")
        assertThat(JiraClient.parseAccountId(mapper.readTree("""{"displayName":"Jane"}"""))).isNull()
        assertThat(JiraClient.parseAccountId(mapper.readTree("null"))).isNull()
        assertThat(JiraClient.parseAccountId(null)).isNull()
    }

    @Test
    fun `a multi-line mention keeps every line and names the person at the start`() {
        val doc = JiraClient.adfMentionDocMultiline("Cruise Developer: two conflicts:\n- a vs b\n- c vs d", "acc-123")

        @Suppress("UNCHECKED_CAST")
        val paragraph = (doc["content"] as List<Map<String, Any>>).single()

        @Suppress("UNCHECKED_CAST")
        val content = paragraph["content"] as List<Map<String, Any>>
        assertEquals(mapOf("type" to "mention", "attrs" to mapOf("id" to "acc-123")), content[0])
        assertEquals(mapOf("type" to "text", "text" to " "), content[1])
        assertEquals("Cruise Developer: two conflicts:", content[2]["text"])
        assertEquals(listOf("text", "hardBreak", "text", "hardBreak", "text"), content.drop(2).map { it["type"] })
        assertEquals("- c vs d", content.last()["text"])
    }

    @Test
    fun `a multi-line text with nobody to mention is the plain multi-line doc`() {
        assertEquals(JiraClient.adfDocMultiline("a\nb"), JiraClient.adfMentionDocMultiline("a\nb", null))
    }
}
