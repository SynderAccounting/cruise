package com.synder.cruise.integration

import java.net.InetAddress
import java.net.NetworkInterface
import mu.KotlinLogging

private val logger = KotlinLogging.logger {}

/** A network, IPv4 or IPv6: [network]'s first [prefix] bits. */
class AddressRange(
    private val network: ByteArray,
    private val prefix: Int,
) {
    fun contains(address: InetAddress): Boolean {
        val bytes = address.address
        if (bytes.size != network.size) return false
        val whole = prefix / BITS
        for (i in 0 until whole) if (bytes[i] != network[i]) return false
        val rest = prefix % BITS
        if (rest == 0) return true
        val mask = (FULL shl (BITS - rest)) and FULL
        return (bytes[whole].toInt() and mask) == (network[whole].toInt() and mask)
    }

    override fun toString(): String = "${InetAddress.getByAddress(network).hostAddress}/$prefix"

    companion object {
        private const val BITS = 8
        private const val FULL = 0xFF
        private const val V4_BYTES = 4

        /** The zero bytes before `ffff` in an IPv4-mapped IPv6 address. */
        private const val MAPPED_ZEROS = 10

        /** The shortest IPv4 prefix taken from an interface; a shorter one is taken as the address alone. */
        private const val SHORTEST_V4 = 8

        /** The shortest IPv6 prefix taken from an interface; a shorter one is taken as the address alone. */
        private const val SHORTEST_V6 = 16

        /**
         * An address literal (never a host name) and its prefix, as `10.0.0.0/8`. An IPv6 literal stays IPv6: Java reads
         * `::ffff:a.b.c.d` as the IPv4 address it maps, so its 16 bytes are rebuilt.
         */
        fun parse(cidr: String): AddressRange {
            val (literal, prefix) = cidr.split('/')
            val parsed = InetAddress.getByName(literal).address
            val bytes = if (':' in literal && parsed.size == V4_BYTES) ByteArray(MAPPED_ZEROS) + byteArrayOf(-1, -1) + parsed else parsed
            return AddressRange(bytes, prefix.toInt())
        }

        /**
         * The networks of the server's own interfaces (in a container, the compose network). A prefix too short to be one network
         * is taken as the address alone. Empty when the system will not say.
         */
        fun ofOwnInterfaces(): List<AddressRange> =
            try {
                NetworkInterface
                    .networkInterfaces()
                    .toList()
                    .flatMap { it.interfaceAddresses }
                    .map { interfaceAddress ->
                        val bytes = interfaceAddress.address.address
                        val whole = bytes.size * BITS
                        val shortest = if (bytes.size == V4_BYTES) SHORTEST_V4 else SHORTEST_V6
                        val prefix = interfaceAddress.networkPrefixLength.toInt().takeIf { it in shortest..whole } ?: whole
                        AddressRange(bytes, prefix)
                    }.also { logger.info { "Outbound address policy: the server's own networks are $it" } }
            } catch (e: Exception) {
                logger.warn(e) { "Outbound address policy: could not read the server's own interfaces: ${e.message}" }
                emptyList()
            }
    }
}
