package com.synder.cruise.integration

import java.net.URI

/**
 * Whether an address an integration answered with is on the server its calls go to: the same scheme, host and port — the
 * port the scheme implies where none is named. Only such an address is followed with the integration's credential: a link
 * in an answer — an attachment's content, the next page of a listing — may name any server, and the token must not go to
 * one Cruise was not set up to call.
 */
internal object SameServer {
    fun of(
        api: URI,
        address: URI,
    ): Boolean =
        api.host != null &&
            api.scheme.equals(address.scheme, ignoreCase = true) &&
            api.host.equals(address.host, ignoreCase = true) &&
            portOf(api) == portOf(address)

    private fun portOf(address: URI): Int =
        when {
            address.port != -1 -> address.port
            address.scheme.equals("https", ignoreCase = true) -> HTTPS_PORT
            address.scheme.equals("http", ignoreCase = true) -> HTTP_PORT
            else -> -1
        }

    private const val HTTPS_PORT = 443
    private const val HTTP_PORT = 80
}
