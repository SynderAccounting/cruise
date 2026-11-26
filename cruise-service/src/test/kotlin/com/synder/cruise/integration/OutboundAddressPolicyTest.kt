package com.synder.cruise.integration

import com.synder.cruise.tenancy.SeedTenancy
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TenantContext
import com.synder.cruise.tenancy.TenantSource
import com.synder.cruise.tenancy.TestTenancy
import com.synder.cruise.tenancy.domain.Organization
import com.synder.cruise.tenancy.domain.OrganizationStatus
import com.synder.cruise.tenancy.repository.OrganizationRepository
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URI
import java.net.UnknownHostException
import java.util.Optional
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatCode
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

/**
 * Where an organization's connections may send the portal: https only, and only to public addresses — every
 * special-purpose range refused, IPv6 and its IPv4-carrying forms included, and the server's own networks — while
 * the seed organization is never held to it, and nobody reaches nothing.
 */
class OutboundAddressPolicyTest {
    private val acmeId = UUID.randomUUID()
    private val acme = Tenant(acmeId, UUID.randomUUID(), "acme")
    private val organizations = mock(OrganizationRepository::class.java)

    init {
        `when`(
            organizations.findById(acmeId),
        ).thenReturn(Optional.of(Organization(slug = "acme", name = "Acme Ltd", status = OrganizationStatus.ACTIVE)))
        // The seed organization's flag, as the migration sets it.
        `when`(organizations.findById(SeedTenancy.ORG_ID)).thenReturn(
            Optional.of(Organization(slug = "acme", name = "Acme", status = OrganizationStatus.ACTIVE, outboundExempt = true)),
        )
    }

    /**
     * The policy with [tenant] as what the work runs as, the hosts of [resolved] resolving to their addresses, and [own] as
     * the server's networks. An address literal resolves to itself; any other host does not resolve — the resolver throws,
     * as the real one does.
     */
    private fun policy(
        tenant: Tenant? = acme,
        resolved: Map<String, List<String>> = emptyMap(),
        own: List<String> = emptyList(),
    ) = OutboundAddressPolicy(
        TenantSource { tenant },
        organizations,
        { host -> resolved[host]?.map { InetAddress.getByName(it) } ?: listOf(literal(host)) },
        own.map(AddressRange::parse),
    )

    private fun literal(host: String): InetAddress = runCatching { InetAddress.ofLiteral(host) }.getOrElse { throw UnknownHostException(host) }

    /** What [OutboundAddressPolicy.check] of git's [address] refuses with, or null when it lets the address through. */
    private fun gitRefusal(
        policy: OutboundAddressPolicy,
        address: String,
    ): String? =
        try {
            policy.check(address)
            null
        } catch (e: OutboundAddressRefused) {
            e.message
        }

    private fun refusal(
        policy: OutboundAddressPolicy,
        url: String,
    ): String? =
        try {
            policy.check(URI(url))
            null
        } catch (e: OutboundAddressRefused) {
            e.message
        }

    @Test
    fun `every special-purpose IPv4 range is refused, its edges included`() {
        val refused =
            listOf(
                "0.0.0.0",
                "0.255.255.255",
                "10.0.0.5",
                "10.255.255.255",
                "100.64.0.1",
                "100.127.255.254",
                "127.0.0.1",
                "127.8.8.8",
                "169.254.169.254",
                "172.16.0.1",
                "172.31.255.255",
                "192.0.0.1",
                "192.0.0.255",
                "192.168.1.1",
                "198.18.0.1",
                "198.19.255.255",
                "224.0.0.1",
                "239.255.255.250",
                "240.0.0.1",
                "255.255.255.255",
            )

        refused.forEach { assertThat(refusal(policy(), "https://$it/")).describedAs(it).isNotNull() }
    }

    @Test
    fun `public IPv4 addresses next to those ranges pass`() {
        val public =
            listOf(
                "1.1.1.1",
                "9.255.255.255",
                "11.0.0.1",
                "100.63.255.255",
                "100.128.0.1",
                "172.15.255.255",
                "172.32.0.1",
                "192.169.0.1",
                "192.0.1.1",
                "198.17.255.255",
                "198.20.0.1",
                "223.255.255.255",
            )

        public.forEach { assertThatCode { policy().check(URI("https://$it/")) }.describedAs(it).doesNotThrowAnyException() }
    }

    @Test
    fun `every special-purpose IPv6 range is refused, and the IPv6 forms that carry a refused IPv4 address`() {
        val refused =
            listOf(
                "::",
                "::1",
                "fe80::1",
                "febf::1",
                "fec0::1",
                "fc00::1",
                "fdff:ffff::1",
                "ff02::1",
                // IPv4-translated, whatever the IPv4 address in it; discard-only.
                "::ffff:0:7f00:1",
                "::ffff:0:808:808",
                "100::1",
                "100::ffff:ffff:ffff:ffff",
                // IPv4-compatible ::127.0.0.1, NAT64 of 10.0.0.5 and of 169.254.169.254, 6to4 of 192.168.1.1, NAT64 for local use, Teredo.
                "::7f00:1",
                "64:ff9b::a00:5",
                "64:ff9b::a9fe:a9fe",
                "2002:c0a8:101::1",
                "64:ff9b:1::1",
                "2001:0:4136:e378:8000:63bf:3fff:fdd2",
            )

        refused.forEach { assertThat(refusal(policy(), "https://[$it]/")).describedAs(it).isNotNull() }
    }

    /** An IPv4-mapped address as a resolver may hand it: Java turns ::ffff:a.b.c.d into the IPv4 address, or keeps it IPv6. */
    @Test
    fun `an IPv4-mapped address is held to the IPv4 ranges, in either form`() {
        val mapped = byteArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, -1, -1, 127, 0, 0, 1)
        val asIpv6 = Inet6Address.getByAddress(null, mapped, -1)

        assertThat(policy().isPublic(InetAddress.getByAddress(mapped))).isFalse()
        assertThat(policy().isPublic(asIpv6)).isFalse()
        assertThat(
            policy().isPublic(
                Inet6Address.getByAddress(
                    null,
                    mapped.copyOf().apply {
                        this[12] = 8
                        this[13] = 8
                        this[14] = 8
                        this[15] = 8
                    },
                    -1,
                ),
            ),
        ).isTrue()
    }

    @Test
    fun `public IPv6 addresses pass, the public IPv4 a NAT64 or 6to4 form carries too`() {
        val public = listOf("2606:4700:4700::1111", "2a00:1450:4001:80b::200e", "64:ff9b::808:808", "2002:808:808::1")

        public.forEach { assertThatCode { policy().check(URI("https://[$it]/")) }.describedAs(it).doesNotThrowAnyException() }
    }

    @Test
    fun `a host is refused when any address it resolves to is not public, and the sentence names both`() {
        val policy = policy(resolved = mapOf("jira.internal" to listOf("93.184.216.34", "10.0.0.5")))

        assertThat(refusal(policy, "https://jira.internal/rest/api/3/myself"))
            .isEqualTo("Cruise only reaches public https addresses for Acme Ltd: jira.internal resolves to 10.0.0.5")
        assertThat(refusal(policy, "https://127.0.0.1:8443/"))
            .isEqualTo("Cruise only reaches public https addresses for Acme Ltd: 127.0.0.1 is not a public address")
    }

    @Test
    fun `an address that is not https is refused before it is resolved, and its user information is not repeated`() {
        val policy = policy(resolved = mapOf("jira.acme.example" to listOf("93.184.216.34")))

        assertThat(refusal(policy, "http://kate:secret@jira.acme.example:8080/rest?token=x"))
            .isEqualTo("Cruise only reaches public https addresses for Acme Ltd: http://jira.acme.example:8080 is not https")
        assertThat(refusal(policy, "file:///etc/passwd")).contains("is not https")
        assertThatCode { policy.check(URI("https://jira.acme.example/rest/api/3/myself")) }.doesNotThrowAnyException()
    }

    @Test
    fun `an address on one of the server's own networks is refused, whatever its range`() {
        val policy = policy(resolved = mapOf("postgres.compose" to listOf("203.0.113.7")), own = listOf("203.0.113.0/24"))

        assertThat(refusal(policy, "https://postgres.compose/")).isEqualTo(
            "Cruise only reaches public https addresses for Acme Ltd: postgres.compose resolves to 203.0.113.7",
        )
        assertThatCode { policy.check(URI("https://203.0.114.7/")) }.doesNotThrowAnyException()
    }

    /** Nothing of the seed organization changes: its own addresses — an http one, an inner one — are its business. */
    @Test
    fun `the seed organization is never held to it, in its project or as its organization`() {
        val seed = policy(tenant = TestTenancy.SEED)
        val organizationOnly = policy(tenant = Tenant(SeedTenancy.ORG_ID, null))

        listOf(seed, organizationOnly).forEach { policy ->
            assertThatCode { policy.check(URI("http://servers.internal:8080/api/servers/status")) }.doesNotThrowAnyException()
            assertThatCode { policy.check(URI("https://127.0.0.1/")) }.doesNotThrowAnyException()
            assertThat(policy.applies()).isFalse()
        }
        assertThat(policy(tenant = acme).applies()).isTrue()
    }

    /**
     * The exemption is the organization's flag, a platform admin's to set — not the seed organization's id. One the
     * admin exempts reaches any address from the next request on; one whose flag is off — every other — is held to it.
     */
    @Test
    fun `an organization a platform admin exempted reaches any address, read again once the switch is changed`() {
        val globexId = UUID.randomUUID()
        val globex = Organization(slug = "globex", name = "Globex", status = OrganizationStatus.ACTIVE)
        `when`(organizations.findById(globexId)).thenReturn(Optional.of(globex))
        val policy = policy(tenant = Tenant(globexId, UUID.randomUUID(), "globex"))

        assertThat(policy.applies()).isTrue()
        assertThat(
            refusal(policy, "http://jira.globex.internal/"),
        ).isEqualTo("Cruise only reaches public https addresses for Globex: http://jira.globex.internal is not https")

        globex.outboundExempt = true
        assertThat(policy.applies()).describedAs("read once, and kept a while").isTrue()
        policy.forget(globexId)

        assertThat(policy.applies()).isFalse()
        assertThatCode { policy.check(URI("http://jira.globex.internal/")) }.doesNotThrowAnyException()
    }

    @Test
    fun `an organization that is not found is held to it`() {
        val gone = UUID.randomUUID()
        `when`(organizations.findById(gone)).thenReturn(Optional.empty())

        assertThat(policy(tenant = Tenant(gone, UUID.randomUUID(), "gone")).applies()).isTrue()
    }

    @Test
    fun `work that runs as nobody reaches no address, the seed organization's public ones neither`() {
        val policy = policy(tenant = TestTenancy.SEED)

        TenantContext.runAsNobody {
            assertThat(refusal(policy, "https://api.github.com/rate_limit")).isEqualTo(OutboundAddressPolicy.NOBODY)
            assertThat(policy.applies()).isTrue()
        }
    }

    /** The platform's own reads, and work with no tenant set, belong to no organization: held to it. */
    @Test
    fun `work of no organization is held to it and says so`() {
        assertThat(refusal(policy(tenant = null), "https://10.0.0.5/")).isEqualTo(
            "Cruise only reaches public https addresses for work of no organization: 10.0.0.5 is not a public address",
        )
        assertThat(refusal(policy(tenant = Tenant.PLATFORM), "http://example.com/")).contains("for work of no organization")
    }

    /**
     * An HTTP request to a host that does not resolve fails as the client would have failed it; git's address is refused,
     * since git resolves the name again by itself.
     */
    @Test
    fun `a host that does not resolve fails an HTTP request as it would have, and git's address is refused`() {
        val policy = policy(resolved = mapOf("empty.example" to emptyList()))

        assertThatThrownBy { policy.check(URI("https://gone.example/rest/api/3/myself")) }.isInstanceOf(UnknownHostException::class.java)
        assertThat(gitRefusal(policy, "https://gone.example/acme/core.git"))
            .isEqualTo("Cruise only reaches public https addresses for Acme Ltd: gone.example does not resolve")
        assertThat(gitRefusal(policy, "https://empty.example/acme/core.git"))
            .isEqualTo("Cruise only reaches public https addresses for Acme Ltd: empty.example resolves to no address")
    }

    /**
     * Git's libcurl reads `0177.0.0.1` as octal — 127.0.0.1 — where Java reads 177.0.0.1, and `0x7f.0.0.1` where Java finds
     * no address: an IPv4 address written any way but `a.b.c.d` is refused before it is resolved, on both paths.
     */
    @Test
    fun `an IPv4 address written other than as a dotted quad of plain decimals is refused`() {
        val policy = policy(resolved = mapOf("123.example" to listOf("93.184.216.34"), "0xdead.example" to listOf("93.184.216.34")))
        val others = listOf("0177.0.0.1", "012.0.0.2", "0x7f.0.0.1", "2130706433", "127.1", "0x7f000001", "1.2.3.4.", "01.1.1.1", "1.1.1.256")

        others.forEach { host ->
            assertThat(refusal(policy, "https://$host/")).describedAs("HTTP: $host").isNotNull()
            assertThat(gitRefusal(policy, "https://$host/acme/core.git")).describedAs("git: $host").isNotNull()
        }
        assertThat(gitRefusal(policy, "https://0177.0.0.1/acme/core.git"))
            .isEqualTo("Cruise only reaches public https addresses for Acme Ltd: 0177.0.0.1 is not a plain a.b.c.d IPv4 address")
        listOf("https://1.1.1.1/", "https://123.example/", "https://0xdead.example/", "https://[2606:4700:4700::1111]/").forEach { url ->
            assertThat(gitRefusal(policy, url)).describedAs(url).isNull()
        }
    }

    @Test
    fun `only a host written as numbers is taken for an IPv4 address`() {
        listOf("0177.0.0.1", "0x7f000001", "127.1", "2130706433", "0X7F.1", "1..2", "10.0.0.1.").forEach {
            assertThat(OutboundAddressPolicy.isOtherIpv4Notation(it)).describedAs(it).isTrue()
        }
        listOf("127.0.0.1", "0.0.0.0", "255.255.255.255", "git.acme.example", "123.example", "0x7f.example", "1e100.net", "::1").forEach {
            assertThat(OutboundAddressPolicy.isOtherIpv4Notation(it)).describedAs(it).isFalse()
        }
    }

    @Test
    fun `a refusal is an integration failure no retry repeats`() {
        assertThatThrownBy { policy().check(URI("https://10.0.0.5/")) }.isInstanceOf(IntegrationException::class.java).hasNoCause()
        assertThat(RetryHelper.isWorthRetrying(OutboundAddressRefused("no"))).isFalse()
    }

    @Test
    fun `the server's own networks are read from its interfaces, loopback among them`() {
        val own = AddressRange.ofOwnInterfaces()

        assertThat(own.any { it.contains(InetAddress.getByName("127.0.0.1")) }).isTrue()
    }
}
