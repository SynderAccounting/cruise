package com.synder.cruise.integration

import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TenantContext
import com.synder.cruise.tenancy.TenantSource
import com.synder.cruise.tenancy.repository.OrganizationRepository
import java.net.InetAddress
import java.net.URI
import java.net.UnknownHostException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Component

/**
 * Where an organization's connections may send the portal. Every integration request asks [check] first through
 * [IntegrationHttp]'s factory (each same-host redirect hop too), and git's clones and fetches ask it as well
 * ([com.synder.cruise.delivery.service.GitExecutor]), so one guard covers every address an organization sets.
 *
 * Work of an organization a platform admin exempted (`outbound_exempt`, off by default) is not held to it. Work running as
 * nobody reaches no address at all. Anything else, the platform's own reads and work with no tenant included, reaches only
 * `https` addresses whose every resolved address is public: outside [NonPublicAddresses] (loopback, private, link-local with
 * the cloud's metadata service, and IETF's other special-purpose ranges) and off the server's own interface networks, read
 * once at startup (the compose network, whatever range Docker gave it). In bridge mode those are the container's
 * interfaces only, so the host's public address is refused only when it falls in one of the ranges.
 *
 * A numeric host must be a plain `a.b.c.d` ([isOtherIpv4Notation]): git's libcurl reads `0177.0.0.1` as octal 127.0.0.1
 * where Java reads 177.0.0.1, so any other notation is refused before it is resolved.
 *
 * Whatever connects resolves the host again. The HTTP client goes through the JVM's address cache (30 s by default), so it
 * connects to the address checked unless that answer expired in between; DNS rebinding timed to that gap is not stopped
 * here, the owner's firewall rule against `169.254.169.254` is. Git resolves with its own libcurl, so it is pinned to the
 * checked addresses ([CheckedAddress]).
 */
@Component
class OutboundAddressPolicy(
    private val tenants: TenantSource,
    private val organizations: OrganizationRepository,
    private val resolve: (host: String) -> List<InetAddress>,
    private val ownNetworks: List<AddressRange>,
) {
    @Autowired
    constructor(tenants: TenantSource, organizations: OrganizationRepository) :
        this(tenants, organizations, { host -> InetAddress.getAllByName(host).toList() }, AddressRange.ofOwnInterfaces())

    /** Organizations besides the flagged ones that reach any address: none in the portal; a test standing in a local server sets it. */
    @Volatile
    internal var exempt: (UUID) -> Boolean = { false }

    /** Each organization's `outbound_exempt` as last read, and when ([System.nanoTime]). */
    private val flags = ConcurrentHashMap<UUID, Pair<Boolean, Long>>()

    /** Whether the work running now is held to the policy: anything but an exempted organization's. */
    fun applies(): Boolean = TenantContext.isNobody() || !exempted(tenants.current())

    /**
     * Lets [uri] through, or throws [OutboundAddressRefused] saying why. A host that does not resolve throws the resolver's
     * [UnknownHostException], which the HTTP client reports as the I/O failure it would have met connecting.
     */
    fun check(uri: URI) {
        if (TenantContext.isNobody()) throw OutboundAddressRefused(NOBODY)
        val tenant = tenants.current()
        if (exempted(tenant)) return
        checked(uri, tenant)
    }

    /**
     * [check] for an address as git is handed one: only a URL counts (`git@host:path` or a local path is no https address). A
     * refusal shows only what follows the last `@`, so a credential written into it is not repeated. A host that does not
     * resolve is refused, since git resolves it again itself. Returns where git is to connect, to pin it; null for an exempt
     * organization's work.
     */
    fun check(address: String): CheckedAddress? {
        if (TenantContext.isNobody()) throw OutboundAddressRefused(NOBODY)
        val tenant = tenants.current()
        if (exempted(tenant)) return null
        val uri = runCatching { URI(address) }.getOrNull()?.takeIf { it.scheme != null }
        if (uri == null) throw refused(tenant, "${address.substringAfterLast('@').ifEmpty { "an empty address" }} is not https")
        return try {
            checked(uri, tenant)
        } catch (e: UnknownHostException) {
            throw refused(tenant, "${uri.host} does not resolve")
        }
    }

    /** [check] past the exemptions: https, a host written plainly, and every address it resolves to public. */
    private fun checked(
        uri: URI,
        tenant: Tenant?,
    ): CheckedAddress {
        if (!uri.scheme.equals(HTTPS, ignoreCase = true)) throw refused(tenant, "${shown(uri)} is not https")
        val host = uri.host?.removeSurrounding("[", "]")?.takeIf { it.isNotEmpty() } ?: throw refused(tenant, "${shown(uri)} names no host")
        if (isOtherIpv4Notation(host)) throw refused(tenant, "$host is not a plain a.b.c.d IPv4 address")
        val resolved = resolve(host).ifEmpty { throw refused(tenant, "$host resolves to no address") }
        val refusedAddress = resolved.firstOrNull { !isPublic(it) }
        if (refusedAddress == null) {
            return CheckedAddress(uri.host, uri.port.takeIf { it >= 0 } ?: HTTPS_PORT, resolved, named = ':' !in host && !isPlainIpv4(host))
        }
        val said = refusedAddress.hostAddress
        throw refused(tenant, if (said.equals(host, ignoreCase = true)) "$said is not a public address" else "$host resolves to $said")
    }

    private fun exempted(tenant: Tenant?): Boolean = tenant != null && (flagged(tenant.orgId) || exempt(tenant.orgId))

    /** [orgId]'s `outbound_exempt`, cached for [FLAG_TTL_SECONDS]; off for an organization not found. */
    private fun flagged(orgId: UUID): Boolean {
        val now = System.nanoTime()
        flags[orgId]?.takeIf { (_, at) -> now - at < TimeUnit.SECONDS.toNanos(FLAG_TTL_SECONDS) }?.let { (flag, _) -> return flag }
        val flag = organizations.findById(orgId).map { it.outboundExempt }.orElse(false)
        flags[orgId] = flag to now
        return flag
    }

    /** Drops [orgId]'s cached flag after a platform admin changed it, so the next request reads it again. */
    fun forget(orgId: UUID) {
        flags.remove(orgId)
    }

    /** Whether [address] is one an organization's request may reach: public, and on none of the server's own networks. */
    fun isPublic(address: InetAddress): Boolean = !NonPublicAddresses.contains(address) && ownNetworks.none { it.contains(address) }

    private fun refused(
        tenant: Tenant?,
        why: String,
    ): OutboundAddressRefused {
        val whose =
            tenant
                ?.takeUnless { it.isPlatform }
                ?.let { organizations.findById(it.orgId).orElse(null)?.name }
                ?: "work of no organization"
        return OutboundAddressRefused("Cruise only reaches public https addresses for $whose: $why")
    }

    /** [uri] as a refusal names it: no user information, no query, so a token pasted into an address is not repeated. */
    private fun shown(uri: URI): String = "${uri.scheme ?: "an address"}://${uri.host ?: ""}${if (uri.port >= 0) ":${uri.port}" else ""}"

    companion object {
        private const val HTTPS = "https"
        private const val HTTPS_PORT = 443

        /** Seconds a flag stays cached, so one changed outside the admin page (by SQL) counts within it. */
        private const val FLAG_TTL_SECONDS = 30L

        const val NOBODY = "Cruise reaches no outside address for a person in no organization"

        /** A label of a host written as numbers, as libcurl reads one: decimal, octal with a leading `0`, or `0x` hex. */
        private val NUMBER = Regex("[0-9]*|0[xX][0-9a-fA-F]*")

        /** A part of a plain IPv4 address: decimal, with no leading zero. */
        private val PLAIN_PART = Regex("0|[1-9][0-9]{0,2}")

        private const val IPV4_PARTS = 4
        private const val BYTE_MAX = 255

        /**
         * Whether [host] is an IPv4 address written other than as `a.b.c.d`: every label a number (decimal, octal or `0x` hex) but
         * not four plain decimal parts 0-255, as `0177.0.0.1`, `0x7f.0.0.1`, `127.1` or `2130706433`. DNS names and IPv6 are not.
         */
        internal fun isOtherIpv4Notation(host: String): Boolean = host.removeSuffix(".").split('.').all { NUMBER.matches(it) } && !isPlainIpv4(host)

        private fun isPlainIpv4(host: String): Boolean {
            val parts = host.split('.')
            return parts.size == IPV4_PARTS && parts.all { PLAIN_PART.matches(it) && it.toInt() <= BYTE_MAX }
        }
    }
}
