package com.synder.cruise.integration

import java.net.InetAddress

/**
 * An address git may connect to: [host] as the URL names it, [port] (443 when it names none) and every address it resolved
 * to, all public. [named] is false for an address literal, which nothing resolves.
 */
data class CheckedAddress(
    val host: String,
    val port: Int,
    val addresses: List<InetAddress>,
    val named: Boolean,
)
