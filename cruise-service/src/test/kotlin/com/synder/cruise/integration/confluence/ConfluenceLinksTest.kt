package com.synder.cruise.integration.confluence

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

/** The page id behind every shape of link Confluence Cloud gives a page — ported from the analyst agent's `confluence_page_id`. */
class ConfluenceLinksTest {
    private val site = "https://acme.atlassian.net"

    @Test
    fun `a page link names its id`() {
        assertThat(ConfluenceLinks.pageIdOf("$site/wiki/spaces/ENG/pages/2800000001/Sync+settings")).isEqualTo("2800000001")
        assertThat(ConfluenceLinks.pageIdOf("$site/wiki/pages/viewpage.action?spaceKey=ENG&pageId=98765")).isEqualTo("98765")
        assertThat(ConfluenceLinks.pageIdOf(" 12345 ")).isEqualTo("12345")
    }

    @Test
    fun `a tiny link is the id's little-endian bytes in base64`() {
        // 1234567 = 0x12D687: bytes 87 D6 12, base64 "h9YS".
        assertThat(ConfluenceLinks.pageIdOf("$site/wiki/x/h9YS")).isEqualTo("1234567")
        // Trailing zero bytes are dropped from the code: 0x0100 is "AAE", padded back to "AAEA".
        assertThat(ConfluenceLinks.pageIdOf("$site/wiki/x/AAE")).isEqualTo("256")
    }

    @Test
    fun `a folder link names its content id, as a page link does`() {
        assertThat(ConfluenceLinks.contentIdOf("$site/wiki/spaces/Private/folder/4100000001")).isEqualTo("4100000001")
        assertThat(ConfluenceLinks.contentIdOf("$site/wiki/spaces/Private/folder/4100000001?atlOrigin=x")).isEqualTo("4100000001")
        assertThat(ConfluenceLinks.contentIdOf("$site/wiki/spaces/ENG/pages/2800000001/Sync")).isEqualTo("2800000001")
        assertThat(ConfluenceLinks.contentIdOf("4100000001")).isEqualTo("4100000001")
        assertThat(ConfluenceLinks.contentIdOf("$site/wiki/spaces/Private/overview")).isNull()
    }

    @Test
    fun `a link names its space by key, a tiny one none`() {
        assertThat(ConfluenceLinks.spaceKeyOf("$site/wiki/spaces/Private")).isEqualTo("Private")
        assertThat(ConfluenceLinks.spaceKeyOf("$site/wiki/spaces/Private/overview?homepageId=1")).isEqualTo("Private")
        assertThat(ConfluenceLinks.spaceKeyOf("$site/wiki/spaces/~5f2b9c/pages/1/Notes")).isEqualTo("~5f2b9c")
        assertThat(ConfluenceLinks.spaceKeyOf("$site/wiki/x/h9YS")).isNull()
    }

    @Test
    fun `anything else names no page`() {
        assertThat(ConfluenceLinks.pageIdOf("$site/wiki/spaces/ENG/overview")).isNull()
        assertThat(ConfluenceLinks.pageIdOf("https://example.com/somewhere")).isNull()
        assertThat(ConfluenceLinks.pageIdOf("")).isNull()
    }

    @Test
    fun `a page of the site is on its host, under the wiki`() {
        assertThat(ConfluenceLinks.onSite("$site/wiki/x/h9YS", site)).isTrue()
        assertThat(ConfluenceLinks.onSite("https://ACME.atlassian.net/wiki/spaces/ENG/pages/1", site)).isTrue()
        assertThat(ConfluenceLinks.onSite("$site/browse/ACME-1", site)).isFalse()
        assertThat(ConfluenceLinks.onSite("https://other.atlassian.net/wiki/spaces/ENG/pages/1", site)).isFalse()
        assertThat(ConfluenceLinks.onSite("not a link", site)).isFalse()
    }
}
