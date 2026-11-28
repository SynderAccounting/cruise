package com.synder.cruise.delivery.service

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/**
 * Links arrive as people write them: bare in a sentence, wrapped in markdown, trailed by a full stop, and
 * pasted twice because the description and its edit both mention the same page.
 */
class DescriptionLinksTest {
    @Test
    fun `an address in prose is found`() {
        val links = DescriptionLinks.find("The contract is documented at https://docs.example.com/api/refunds and agreed.")

        assertThat(links).containsExactly("https://docs.example.com/api/refunds")
    }

    @Test
    fun `plain http counts too`() {
        assertThat(DescriptionLinks.find("http://internal.tool/report/17")).containsExactly("http://internal.tool/report/17")
    }

    /** The design reader already fetches those, renders their frames and downloads their pictures. */
    @Test
    fun `a Figma link is left to the design reader`() {
        val links =
            DescriptionLinks.find(
                "mock: https://www.figma.com/design/AbCdEf123456/Checkout?node-id=1-23 spec: https://docs.example.com/spec",
            )

        assertThat(links).containsExactly("https://docs.example.com/spec")
    }

    @Test
    fun `the same page linked twice is one link`() {
        val links = DescriptionLinks.find("see https://docs.example.com/spec — and again https://docs.example.com/spec")

        assertThat(links).containsExactly("https://docs.example.com/spec")
    }

    @Test
    fun `trailing punctuation from prose is not part of the link`() {
        assertThat(DescriptionLinks.find("read https://docs.example.com/spec.")).containsExactly("https://docs.example.com/spec")
    }

    @Test
    fun `a markdown link does not swallow the closing bracket`() {
        assertThat(DescriptionLinks.find("[the spec](https://docs.example.com/spec)")).containsExactly("https://docs.example.com/spec")
    }

    @Test
    fun `links are listed in the order the body mentions them`() {
        val links = DescriptionLinks.find("first https://a.example/1 then https://b.example/2")

        assertThat(links).containsExactly("https://a.example/1", "https://b.example/2")
    }

    @Test
    fun `a body with no links, and no body at all, yield nothing`() {
        assertThat(DescriptionLinks.find("Refunds must be excluded from the total.")).isEmpty()
        assertThat(DescriptionLinks.find(null)).isEmpty()
    }
}
