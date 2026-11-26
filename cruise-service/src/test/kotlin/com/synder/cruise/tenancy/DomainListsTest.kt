package com.synder.cruise.tenancy

import com.synder.cruise.settings.domain.PlatformSettingKeys
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

/** The lists of email domains — the company domains, Google's consumer domains — matched as ALLOWED_EMAIL_DOMAINS is. */
class DomainListsTest {
    private val key = PlatformSettingKeys.COMPANY_DOMAINS
    private val validator = DomainLists()

    @Test
    fun `a domain is matched whole and in any case`() {
        val domains = listOf("acme.example")

        assertThat(DomainLists.includes(domains, "kate@acme.example")).isTrue()
        assertThat(DomainLists.includes(domains, "Kate@ACME.example")).isTrue()
        assertThat(DomainLists.includes(domains, "kate@eu.acme.example")).isFalse()
        assertThat(DomainLists.includes(domains, "kate@acme.example.evil.example")).isFalse()
        assertThat(DomainLists.includes(domains, "kate@gmail.com")).isFalse()
        assertThat(DomainLists.includes(domains, "acme.example")).isFalse()
        assertThat(DomainLists.includes(emptyList(), "kate@acme.example")).describedAs("an empty list names no domain").isFalse()
        assertThat(DomainLists.lists(domains, " ACME.example ")).describedAs("a Workspace's domain, as hd names it").isTrue()
        assertThat(DomainLists.lists(domains, "eu.acme.example")).isFalse()
        assertThat(DomainLists.lists(domains, "")).isFalse()
    }

    @Test
    fun `the list is read trimmed, without a leading at sign and in lower case, and anything but an array of strings is none`() {
        assertThat(DomainLists.parse("""[" Acme.example ", "@partner.io"]""")).containsExactly("acme.example", "partner.io")
        assertThat(DomainLists.parse("[]")).isEmpty()
        assertThat(DomainLists.parse("acme.example")).isNull()
        assertThat(DomainLists.parse("""{"domains": ["acme.example"]}""")).isNull()
        assertThat(DomainLists.parse("[1]")).isNull()
    }

    @Test
    fun `a list of domains is saved as it is, and so is an empty one`() {
        assertThat(validator.validate(key, """["acme.example", "partner.io"]""")).isEqualTo("""["acme.example", "partner.io"]""")
        assertThat(validator.validate(key, "[]")).isEqualTo("[]")
        assertThat(validator.validate("delivery.other", "anything")).isEqualTo("anything")
    }

    /** Google's consumer domains are the same kind of list, checked the same way. */
    @Test
    fun `Google's consumer domains are checked as the company domains are`() {
        val consumer = PlatformSettingKeys.GOOGLE_CONSUMER_DOMAINS

        assertThat(validator.validate(consumer, """["gmail.com", "googlemail.com"]""")).isEqualTo("""["gmail.com", "googlemail.com"]""")
        assertThat(validator.validate(consumer, "[]")).isEqualTo("[]")
        assertThatThrownBy {
            validator.validate(
                consumer,
                "gmail.com",
            )
        }.hasMessage("""$consumer is a JSON array of email domains, such as ["gmail.com"]""")
        assertThatThrownBy { validator.validate(consumer, """["*"]""") }.hasMessageContaining("\"*\" is not an email domain")
    }

    @Test
    fun `a value that is no list of domains is refused, a wildcard and an address included`() {
        assertThatThrownBy { validator.validate(key, "acme.example") }.hasMessageContaining("is a JSON array of email domains")
        assertThatThrownBy { validator.validate(key, """["*"]""") }.hasMessageContaining("\"*\" is not an email domain")
        assertThatThrownBy { validator.validate(key, """["kate@acme.example"]""") }.hasMessageContaining("is not an email domain")
        assertThatThrownBy { validator.validate(key, """["localhost"]""") }.hasMessageContaining("is not an email domain")
    }
}
