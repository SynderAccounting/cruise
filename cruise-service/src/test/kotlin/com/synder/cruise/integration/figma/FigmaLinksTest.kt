package com.synder.cruise.integration.figma

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * Links arrive as people paste them: three URL shapes are in circulation, the node id is written one way
 * in a URL and another in the API, and a ticket body wraps them in markdown and punctuation.
 */
class FigmaLinksTest {
    @Test
    fun `the three URL shapes all yield the file key`() {
        val refs =
            FigmaLinks.find(
                "old: https://www.figma.com/file/AbCdEf123456/Checkout",
                "new: https://www.figma.com/design/GhIjKl789012/Checkout",
                "proto: https://figma.com/proto/MnOpQr345678/Checkout",
            )

        assertThat(refs.map { it.fileKey })
            .containsExactly("AbCdEf123456", "GhIjKl789012", "MnOpQr345678")
    }

    @Test
    fun `a node id in today's dash form becomes the API's colon form`() {
        val refs = FigmaLinks.find("https://www.figma.com/design/AbCdEf123456/Checkout?node-id=1-23")

        assertThat(refs.single().nodeId).isEqualTo("1:23")
    }

    @Test
    fun `the older percent-encoded node id is understood too`() {
        val refs = FigmaLinks.find("https://www.figma.com/file/AbCdEf123456/Checkout?node-id=42%3A17&t=xyz")

        assertThat(refs.single().nodeId).isEqualTo("42:17")
    }

    @Test
    fun `a node id with a broken escape is taken as written, and fails nothing`() {
        val refs =
            FigmaLinks.find(
                "cut short: https://www.figma.com/design/AbCdEf123456/Checkout?node-id=1%",
                "garbled: https://www.figma.com/design/GhIjKl789012/Checkout?node-id=1-2%zz",
            )

        assertThat(refs.map { it.nodeId }).containsExactly("1%", "1:2%zz")
    }

    @Test
    fun `a link to the whole file names no node`() {
        assertThat(FigmaLinks.find("https://www.figma.com/design/AbCdEf123456/Checkout").single().nodeId).isNull()
    }

    @Test
    fun `the same frame linked twice is one design`() {
        val refs =
            FigmaLinks.find(
                "in the description: https://www.figma.com/design/AbCdEf123456/X?node-id=1-23",
                "and again in a comment: https://www.figma.com/design/AbCdEf123456/X?node-id=1-23&t=abc",
            )

        assertThat(refs).hasSize(1)
    }

    @Test
    fun `two frames of one file are two designs`() {
        val refs =
            FigmaLinks.find(
                "https://www.figma.com/design/AbCdEf123456/X?node-id=1-23 and https://www.figma.com/design/AbCdEf123456/X?node-id=9-99",
            )

        assertThat(refs.map { it.nodeId }).containsExactly("1:23", "9:99")
    }

    @Test
    fun `trailing punctuation from prose is not part of the link`() {
        val refs = FigmaLinks.find("see the mock at https://www.figma.com/design/AbCdEf123456/Checkout.")

        assertThat(refs.single().url).endsWith("/Checkout")
    }

    @Test
    fun `a markdown link does not swallow the closing bracket`() {
        val refs = FigmaLinks.find("[the design](https://www.figma.com/design/AbCdEf123456/Checkout?node-id=1-23)")

        assertThat(refs.single().nodeId).isEqualTo("1:23")
        assertThat(refs.single().url).doesNotContain(")")
    }

    @Test
    fun `text with no Figma link yields nothing, including a lookalike host`() {
        assertThat(FigmaLinks.find("nothing here", null, "https://notfigma.com/design/AbCdEf123456/X")).isEmpty()
    }
}
