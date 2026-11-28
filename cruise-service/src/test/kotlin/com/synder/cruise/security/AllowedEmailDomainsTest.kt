package com.synder.cruise.security

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

/** Who may sign in, by Google or by password: one list for both, ALLOWED_EMAIL_DOMAINS. */
class AllowedEmailDomainsTest {
    /** Nothing set narrows nothing: the sign-up mode, the invitations and the company domains decide who gets an account. */
    @Test
    fun `nothing configured lets any account in`() {
        val domains = AllowedEmailDomains(domains = "")

        assertThat(domains.anyAccount).isTrue()
        assertThat(domains.domains).isEmpty()
        assertThat(domains.allows("kate@acme.example")).isTrue()
        assertThat(domains.allows("anna@partner.io")).isTrue()
        assertThat(domains.allows("not-an-email")).isFalse()
        assertThat(domains.describe()).isEqualTo("any")
        assertThat(AllowedEmailDomains(domains = " ").anyAccount).isTrue()
    }

    @Test
    fun `the list is read leniently`() {
        val domains = AllowedEmailDomains(domains = " Acme.example, @acme.test ,")

        assertThat(domains.domains).containsExactly("acme.example", "acme.test")
        assertThat(domains.allows("kate@acme.test")).isTrue()
        assertThat(domains.allows("anna@partner.io")).isFalse()
    }

    @Test
    fun `a domain is matched whole and regardless of case`() {
        val domains = AllowedEmailDomains(domains = "acme.example")

        assertThat(domains.allows("Kate@Acme.EXAMPLE")).isTrue()
        assertThat(domains.allows("kate@eu.acme.example")).isFalse()
        assertThat(domains.allows("kate@notacme.example")).isFalse()
        assertThat(domains.allows("acme.example")).isFalse()
    }

    @Test
    fun `a star lets any account in`() {
        val domains = AllowedEmailDomains(domains = "*")

        assertThat(domains.anyAccount).isTrue()
        assertThat(domains.allows("anyone@example.org")).isTrue()
        assertThat(domains.allows("not-an-email")).isFalse()
    }

    /** Set by mistake to something that names no domain, the portal must not quietly open to everyone. */
    @Test
    fun `a list that names no domain stops the portal from starting`() {
        assertThatThrownBy { AllowedEmailDomains(domains = " , ,") }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessageContaining("ALLOWED_EMAIL_DOMAINS")
    }

    @Test
    fun `the domains are named the way a person reads them`() {
        assertThat(AllowedEmailDomains(domains = "acme.example,acme.test").describe()).isEqualTo("@acme.example, @acme.test")
        assertThat(AllowedEmailDomains(domains = "*").describe()).isEqualTo("any")
        assertThat(AllowedEmailDomains(domains = "partner.io").refusal()).isEqualTo("Only @partner.io accounts are allowed")
    }
}
