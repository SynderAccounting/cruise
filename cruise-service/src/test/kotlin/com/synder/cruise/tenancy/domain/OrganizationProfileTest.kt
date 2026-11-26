package com.synder.cruise.tenancy.domain

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

/** A new organization's name, website and slug: the rules the wizard checks and the slug it is given. */
class OrganizationProfileTest {
    private val none: (String) -> Boolean = { false }

    @Test
    fun `a slug is the name's letters, digits and hyphens in lower case, every other run a hyphen`() {
        assertThat(OrganizationProfile.slugOf("Acme Ltd", none)).isEqualTo("acme-ltd")
        assertThat(OrganizationProfile.slugOf("  ACME, Inc. (EU) ", none)).isEqualTo("acme-inc-eu")
        assertThat(OrganizationProfile.slugOf("Zürich Bank", none)).isEqualTo("z-rich-bank")
        assertThat(OrganizationProfile.slugOf("--a--b--", none)).isEqualTo("a--b")
    }

    @Test
    fun `a name with nothing a slug can keep is an organization`() {
        assertThat(OrganizationProfile.slugOf("カモミール", none)).isEqualTo("organization")
        assertThat(OrganizationProfile.slugOf("!!!", none)).isEqualTo("organization")
    }

    @Test
    fun `a slug is cut to 63 characters, with no hyphen left at the cut`() {
        val slug = OrganizationProfile.slugOf("a".repeat(62) + " b", none)

        assertThat(slug).isEqualTo("a".repeat(62))
        assertThat(OrganizationProfile.slugOf("x".repeat(100), none)).hasSize(63)
    }

    /** A count would tell the creator how many organizations share the name: a taken slug gets a random suffix instead. */
    @Test
    fun `a slug another organization has gets a hyphen and four random letters or digits, within 63 characters`() {
        assertThat(OrganizationProfile.slugOf("Acme", setOf("acme")::contains)).matches("acme-[a-z0-9]{4}")
        assertThat((1..20).map { OrganizationProfile.slugOf("Acme", setOf("acme")::contains) }.toSet())
            .describedAs("drawn, not counted")
            .hasSizeGreaterThan(1)

        val long = "y".repeat(63)
        assertThat(OrganizationProfile.slugOf(long, setOf(long)::contains)).matches("y{58}-[a-z0-9]{4}")
        assertThat(OrganizationProfile.slugOf("カモミール", setOf("organization")::contains)).matches("organization-[a-z0-9]{4}")
    }

    @Test
    fun `a suffix that is taken too is drawn again`() {
        val asked = mutableListOf<String>()
        val slug =
            OrganizationProfile.slugOf("Acme") {
                asked += it
                it == "acme" || asked.size < 4
            }

        assertThat(asked).hasSize(4)
        assertThat(slug).isEqualTo(asked.last()).matches("acme-[a-z0-9]{4}")
    }

    @Test
    fun `a name is 1 to 200 characters, trimmed`() {
        assertThat(OrganizationProfile.nameOf("  Acme Ltd ")).isEqualTo("Acme Ltd")
        assertThat(OrganizationProfile.nameOf("n".repeat(200))).hasSize(200)
        for (refused in listOf(null, "", "   ", "n".repeat(201))) {
            assertThatThrownBy { OrganizationProfile.nameOf(refused) }
                .describedAs("$refused")
                .isInstanceOf(IllegalArgumentException::class.java)
                .hasMessage(OrganizationProfile.NAME_PROBLEM)
        }
    }

    @Test
    fun `a name with a control character in it is refused, as a person's name is`() {
        assertThat(OrganizationProfile.nameOf("Zürich Bank · EU")).isEqualTo("Zürich Bank · EU")
        for (refused in listOf("Acme\nLtd", "Acme\tLtd", "Acme\u0000", "Acme\u007F Ltd", "Acme\u0085Ltd")) {
            assertThatThrownBy { OrganizationProfile.nameOf(refused) }
                .describedAs(refused)
                .isInstanceOf(IllegalArgumentException::class.java)
                .hasMessage(OrganizationProfile.NAME_CONTROL_PROBLEM)
        }
    }

    @Test
    fun `a website is an http or https address of up to 255 characters, or none`() {
        assertThat(OrganizationProfile.websiteOf(" https://acme.example/about ")).isEqualTo("https://acme.example/about")
        assertThat(OrganizationProfile.websiteOf("HTTP://acme.example")).isEqualTo("HTTP://acme.example")
        assertThat(OrganizationProfile.websiteOf(null)).isNull()
        assertThat(OrganizationProfile.websiteOf("  ")).isNull()
        assertThat(OrganizationProfile.websiteOf("https://acme.example/" + "p".repeat(234))).hasSize(255)
        for (refused in listOf("acme.example", "ftp://acme.example", "https://acme")) {
            assertThatThrownBy { OrganizationProfile.websiteOf(refused) }
                .describedAs(refused)
                .isInstanceOf(IllegalArgumentException::class.java)
                .hasMessage(OrganizationProfile.WEBSITE_PROBLEM)
        }
        assertThatThrownBy { OrganizationProfile.websiteOf("https://acme.example/" + "p".repeat(235)) }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessage(OrganizationProfile.WEBSITE_LENGTH_PROBLEM)
    }
}
