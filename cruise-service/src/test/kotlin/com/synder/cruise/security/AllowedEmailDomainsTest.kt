package com.synder.cruise.security

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

/** Who may sign in, by Google or by password: one list for both, ALLOWED_EMAIL_DOMAINS. */
class AllowedEmailDomainsTest {
    /** No company's domain is a default. Fail-shut: with nothing set, nobody signs in. */
    @Test
    fun `nothing configured lets nobody in - no company's domain is a default`() {
        val domains = AllowedEmailDomains(domains = "")

        assertThat(domains.domains).isEmpty()
        assertThat(domains.anyAccount).isFalse()
        assertThat(domains.allows("kate@acme.example")).isFalse()
        assertThat(domains.allows("anna@partner.io")).isFalse()
        assertThat(domains.describe()).isEqualTo("no")
        assertThat(domains.refusal()).isEqualTo("No account may sign in yet: this portal allows no email domain")
        assertThat(AllowedEmailDomains(domains = "partner.io").refusal()).isEqualTo("Only @partner.io accounts are allowed")
    }

    /**
     * Fail-shut in every profile: application.yml reads ALLOWED_EMAIL_DOMAINS with no default in its one document — dev
     * included, which is also what a jar started with no profile runs. A local run is given `*` by its launcher instead:
     * Gradle's bootRun, only while the variable is not set, and the local compose file.
     */
    @Test
    fun `no profile lets any account in by itself - only the local launchers let a local run do so`() {
        val documents =
            org.springframework.boot.env
                .YamlPropertySourceLoader()
                .load(
                    "application.yml",
                    org.springframework.core.io
                        .ClassPathResource("application.yml"),
                )
        val unset = { raw: String -> Regex("""^\$\{ALLOWED_EMAIL_DOMAINS:(.*)}$""").matchEntire(raw)!!.groupValues[1] }

        val main = documents.single().getProperty("app.allowed-email-domains").toString()
        assertThat(unset(main)).isEmpty()
        assertThat(AllowedEmailDomains(domains = unset(main)).domains).isEmpty()
        assertThat(AllowedEmailDomains(domains = unset(main)).anyAccount).isFalse()

        val bootRun =
            java.io
                .File("build.gradle")
                .readText()
                .substringAfter("bootRun {")
                .substringBefore("\n}")
        assertThat(bootRun)
            .contains("if (!System.getenv('ALLOWED_EMAIL_DOMAINS')) {")
            .contains("environment 'ALLOWED_EMAIL_DOMAINS', '*'")
        assertThat(java.io.File("../docker/docker-compose.yml").readText()).contains("ALLOWED_EMAIL_DOMAINS: ${'$'}{ALLOWED_EMAIL_DOMAINS:-*}")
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
    }
}
