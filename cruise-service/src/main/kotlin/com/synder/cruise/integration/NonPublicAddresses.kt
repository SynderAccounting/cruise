package com.synder.cruise.integration

import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress

/**
 * IETF's special-purpose ranges no organization's request may reach, and the IPv6 forms carrying an IPv4 address, which is
 * checked again as itself.
 */
internal object NonPublicAddresses {
    private val V4 =
        listOf(
            "0.0.0.0/8",
            "10.0.0.0/8",
            "100.64.0.0/10",
            "127.0.0.0/8",
            "169.254.0.0/16",
            "172.16.0.0/12",
            "192.0.0.0/24",
            "192.168.0.0/16",
            "198.18.0.0/15",
            "224.0.0.0/4",
            "240.0.0.0/4",
        ).map(AddressRange::parse)

    private val V6 =
        listOf(
            "::/128",
            "::1/128",
            "fe80::/10",
            "fec0::/10",
            "fc00::/7",
            "ff00::/8",
            // IPv4-translated (RFC 2765), and discard-only (RFC 6666).
            "::ffff:0:0:0/96",
            "100::/64",
            // NAT64 for local use (RFC 8215): never global.
            "64:ff9b:1::/48",
            // Teredo: its IPv4 addresses are hidden in it.
            "2001::/32",
        ).map(AddressRange::parse)

    /** IPv6 forms that carry an IPv4 address: where it starts in the 16 bytes. */
    private val EMBEDDING =
        listOf(
            // IPv4-mapped ::ffff:a.b.c.d and IPv4-compatible ::a.b.c.d.
            AddressRange.parse("::ffff:0:0/96") to 12,
            AddressRange.parse("::/96") to 12,
            // NAT64's well-known prefix (RFC 6052).
            AddressRange.parse("64:ff9b::/96") to 12,
            // 6to4 (RFC 3056).
            AddressRange.parse("2002::/16") to 2,
        )

    fun contains(address: InetAddress): Boolean =
        when (address) {
            is Inet4Address -> V4.any { it.contains(address) }
            is Inet6Address -> V6.any { it.contains(address) } || embedded(address)?.let(::contains) == true
            else -> true
        }

    private fun embedded(address: Inet6Address): InetAddress? {
        val bytes = address.address
        val (_, at) = EMBEDDING.firstOrNull { (range, _) -> range.contains(address) } ?: return null
        return InetAddress.getByAddress(bytes.copyOfRange(at, at + 4))
    }
}
