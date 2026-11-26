package com.synder.cruise.sources.render

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** Any JSON answer as markdown — the generic rendering of the analyst agent's renderer, knowing no service. */
class JsonMarkdownTest {
    private val markdown = JsonMarkdown(JsonLimits(stringChars = 40, listItems = 3, labelKeys = listOf("txnType", "name")))

    private fun render(json: String) = markdown.render(JsonMarkdown.MAPPER.readTree(json)).joinToString("\n")

    @Test
    fun `a page of flat records is a table under its count`() {
        val page =
            render(
                """{"content":[{"id":1,"status":"OK","amount":10.50},{"id":2,"status":"FAILED","note":""}],
                   "totalElements":37,"pageable":{"pageNumber":0,"pageSize":2}}""",
            )

        assertThat(page).isEqualTo(
            """
            _2 of 37 — page 0, 2 per page._

            | id | status | amount |
            |---|---|---|
            | 1 | OK | 10.50 |
            | 2 | FAILED |  |
            """.trimIndent(),
        )
    }

    @Test
    fun `an object is a field table, and what is nested a YAML-like block - JSON in a string unpacked`() {
        val page =
            render(
                """{"id":400000001,"status":"SYNCED","empty":"","paid":true,
                   "data":"{\"type\":\"CHARGE\",\"lines\":[{\"sku\":\"A\",\"qty\":2}],\"memo\":null}"}""",
            )

        assertThat(page).isEqualTo(
            """
            | Field | Value |
            |---|---|
            | id | 400000001 |
            | status | SYNCED |
            | paid | true |

            **data**

            ```yaml
            type: CHARGE
            lines:
              - sku: A
                qty: 2
            ```
            """.trimIndent(),
        )
    }

    @Test
    fun `records too nested for a table are numbered blocks, named by the label keys`() {
        val page = render("""[{"txnType":"INVOICE","lines":[1,2]},{"name":"Fees","rules":{"on":true}},{"id":9,"x":{"y":1}}]""")

        assertThat(page)
            .contains("**1. INVOICE**")
            .contains("**2. Fees**")
            .contains("**3. id 9**")
            .contains("lines:\n  - 1\n  - 2")
    }

    @Test
    fun `a long list and a long value say how much is not shown`() {
        assertThat(render("""[1,2,3,4,5]""")).isEqualTo("- 1\n- 2\n- 3\n_… 2 more not shown._")
        assertThat(render("\"${"a".repeat(50)}\"")).isEqualTo("a".repeat(40) + " … (10 more characters)")
    }

    @Test
    fun `text with lines stays text, and nothing is an empty answer`() {
        assertThat(render("\"id,amount\\n1,10.50\"")).isEqualTo("```text\nid,amount\n1,10.50\n```")
        assertThat(render("{}")).isEqualTo("_Empty._")
        assertThat(render("[]")).isEqualTo("_None._")
    }

    @Test
    fun `a page past its limit is cut, saying how long it ran`() {
        assertThat(JsonMarkdown.cap("abcdef", 3)).isEqualTo("abc\n\n_… cut: the page ran to 6 characters._\n")
        assertThat(JsonMarkdown.cap("abc", 3)).isEqualTo("abc")
    }
}
