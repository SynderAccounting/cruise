package com.synder.cruise.sources.render

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** Jira's rich text as markdown — the Python agent's adf.py, node by node: nothing it showed may go missing here. */
class AdfMarkdownTest {
    private val mapper = ObjectMapper()

    private fun doc(vararg blocks: String): JsonNode = mapper.readTree("""{"type":"doc","content":[${blocks.joinToString(",")}]}""")

    private fun text(
        value: String,
        marks: String = "",
    ) = """{"type":"text","text":${mapper.writeValueAsString(value)}${if (marks.isEmpty()) "" else ""","marks":[$marks]"""}}"""

    private fun paragraph(vararg inlines: String) = """{"type":"paragraph","content":[${inlines.joinToString(",")}]}"""

    @Test
    fun `paragraphs are separated by a blank line`() {
        assertThat(AdfMarkdown().render(doc(paragraph(text("One")), paragraph(text("Two"))))).isEqualTo("One\n\nTwo")
    }

    @Test
    fun `a heading sits below the section it is rendered in`() {
        val heading = """{"type":"heading","attrs":{"level":2},"content":[${text("Steps")}]}"""

        assertThat(AdfMarkdown(headingOffset = 2).render(doc(heading))).isEqualTo("#### Steps")
        assertThat(AdfMarkdown().render(doc(heading), headingOffset = 5)).isEqualTo("###### Steps")
    }

    @Test
    fun `lists keep their shape, a nested list indented under its item`() {
        val nested = """{"type":"bulletList","content":[{"type":"listItem","content":[${paragraph(text("inner"))}]}]}"""
        val ordered =
            """{"type":"orderedList","content":[
              {"type":"listItem","content":[${paragraph(text("first"))},$nested]},
              {"type":"listItem","content":[${paragraph(text("second"))}]}]}"""

        assertThat(AdfMarkdown().render(doc(ordered))).isEqualTo("1. first\n   - inner\n2. second")
    }

    @Test
    fun `a task list shows what is done`() {
        val tasks =
            """{"type":"taskList","content":[
              {"type":"taskItem","attrs":{"state":"DONE"},"content":[${text("shipped")}]},
              {"type":"taskItem","attrs":{"state":"TODO"},"content":[${text("tested")}]}]}"""

        assertThat(AdfMarkdown().render(doc(tasks))).isEqualTo("- [x] shipped\n- [ ] tested")
    }

    @Test
    fun `a code block keeps its language and its text`() {
        val code = """{"type":"codeBlock","attrs":{"language":"json"},"content":[${text("{\"a\": 1}")}]}"""

        assertThat(AdfMarkdown().render(doc(code))).isEqualTo("```json\n{\"a\": 1}\n```")
    }

    @Test
    fun `quotes, panels and collapsed blocks are shown, each line quoted`() {
        val quote = """{"type":"blockquote","content":[${paragraph(text("said"))},${paragraph(text("twice"))}]}"""
        val panel = """{"type":"panel","attrs":{"panelType":"warning"},"content":[${paragraph(text("careful"))}]}"""
        val expand = """{"type":"expand","attrs":{"title":"Logs"},"content":[${paragraph(text("payload"))}]}"""
        val untitled = """{"type":"nestedExpand","attrs":{},"content":[${paragraph(text("x"))}]}"""

        assertThat(AdfMarkdown().render(doc(quote))).isEqualTo("> said\n>\n> twice")
        assertThat(AdfMarkdown().render(doc(panel))).isEqualTo("> **warning:** careful")
        assertThat(AdfMarkdown().render(doc(expand))).isEqualTo("> **Collapsed block: Logs**\n>\n> payload")
        assertThat(AdfMarkdown().render(doc(untitled))).isEqualTo("> **Collapsed block: untitled**\n>\n> x")
    }

    @Test
    fun `a table keeps its rows, cells escaped and on one line`() {
        fun cell(value: String) = """{"type":"tableCell","content":[${paragraph(text(value))}]}"""
        val table =
            """{"type":"table","content":[
              {"type":"tableRow","content":[${cell("Name")},${cell("Value")}]},
              {"type":"tableRow","content":[${cell("a|b")}]}]}"""

        assertThat(AdfMarkdown().render(doc(table))).isEqualTo("| Name | Value |\n|---|---|\n| a\\|b |  |")
    }

    @Test
    fun `a rule, cards and inline nodes say what they are`() {
        val inline =
            paragraph(
                """{"type":"mention","attrs":{"text":"@Ann"}}""",
                text(" "),
                """{"type":"emoji","attrs":{"shortName":":ok:","text":"👌"}}""",
                text(" "),
                """{"type":"status","attrs":{"text":"DONE"}}""",
                text(" "),
                """{"type":"date","attrs":{"timestamp":"1700000000000"}}""",
                text(" "),
                """{"type":"inlineCard","attrs":{"url":"https://x.atlassian.net/browse/ACME-2"}}""",
            )

        assertThat(AdfMarkdown().render(doc("""{"type":"rule"}"""))).isEqualTo("---")
        assertThat(AdfMarkdown().render(doc("""{"type":"blockCard","attrs":{"url":"https://example.com/a"}}"""))).isEqualTo("https://example.com/a")
        assertThat(AdfMarkdown().render(doc(inline))).isEqualTo("@Ann 👌 [DONE] 2023-11-14 https://x.atlassian.net/browse/ACME-2")
    }

    @Test
    fun `media links to the saved attachment, or names the one that is not saved`() {
        val image = """{"type":"mediaSingle","content":[{"type":"media","attrs":{"alt":"shot.png","id":"1"}}]}"""
        val file = """{"type":"mediaGroup","content":[{"type":"media","attrs":{"alt":"spec.pdf","id":"2"}}]}"""
        val saved = mapOf("shot.png" to "attachments/shot.png", "spec.pdf" to "attachments/spec.pdf")
        val linked = AdfMarkdown(mediaLink = { attrs -> attrs["alt"]?.asText()?.let { name -> saved[name]?.let { name to it } } })

        assertThat(linked.render(doc(image))).isEqualTo("![shot.png](<attachments/shot.png>)")
        assertThat(linked.render(doc(file))).isEqualTo("[spec.pdf](<attachments/spec.pdf>)")
        assertThat(AdfMarkdown().render(doc(image))).isEqualTo("[attachment: shot.png]")
    }

    @Test
    fun `marks wrap the words, the spaces stay outside them`() {
        val marked =
            paragraph(
                text("As a ", """{"type":"strong"}"""),
                text("user", """{"type":"em"}"""),
                text(" run "),
                text("make", """{"type":"code"}"""),
                text(" "),
                text("old", """{"type":"strike"}"""),
            )

        assertThat(AdfMarkdown().render(doc(marked))).isEqualTo("**As a** *user* run `make` ~~old~~")
    }

    @Test
    fun `a link keeps its target, and a bare link stays bare`() {
        val links =
            paragraph(
                text("the spec", """{"type":"link","attrs":{"href":"https://example.com/spec"}}"""),
                text(" "),
                text("https://example.com/x", """{"type":"link","attrs":{"href":"https://example.com/x"}}"""),
            )

        assertThat(AdfMarkdown().render(doc(links))).isEqualTo("[the spec](https://example.com/spec) https://example.com/x")
    }

    @Test
    fun `a hard break ends the line inside a paragraph`() {
        assertThat(AdfMarkdown().render(doc(paragraph(text("one"), """{"type":"hardBreak"}""", text("two"))))).isEqualTo("one  \ntwo")
    }

    @Test
    fun `a node it does not know is rendered from its children and named, never dropped`() {
        val renderer = AdfMarkdown()
        val strange = """{"type":"layoutSection","content":[{"type":"layoutColumn","content":[${paragraph(text("kept"))}]}]}"""

        assertThat(renderer.render(doc(strange))).isEqualTo("kept")
        assertThat(renderer.unknown).containsExactlyInAnyOrder("layoutSection", "layoutColumn")
    }

    @Test
    fun `a plain text field is its text, and nothing is nothing`() {
        assertThat(AdfMarkdown().render(mapper.readTree("\"  plain  \""))).isEqualTo("plain")
        assertThat(AdfMarkdown().render(null)).isEmpty()
        assertThat(AdfMarkdown().render(mapper.readTree("null"))).isEmpty()
    }
}
