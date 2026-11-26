package com.synder.cruise.integration

/**
 * Clients that own a connection pool — S3's, CloudWatch Logs' — one per connection (an address and its credentials): a
 * project with a connection of its own gets its own client, projects on the same connection share one, and no project's
 * client is closed because another project's connection differs. The [capacity] most recently used are kept; one used
 * longer ago than those — a connection whose settings changed, or that nobody reads any more — is closed.
 */
class ConnectionClients<K : Any, C : Any>(
    private val capacity: Int,
    private val close: (C) -> Unit,
) {
    /** In the order of use, least recent first. */
    private val clients = LinkedHashMap<K, C>(capacity + 1, LOAD_FACTOR, true)

    /** The client of [connection]: the one kept for it, else one [build] makes now. */
    @Synchronized
    fun get(
        connection: K,
        build: (K) -> C,
    ): C {
        clients[connection]?.let { return it }
        val client = build(connection)
        clients[connection] = client
        if (clients.size > capacity) clients.remove(clients.keys.first())?.let(close)
        return client
    }

    /** Closes every client kept, as the application stops. */
    @Synchronized
    fun closeAll() {
        clients.values.forEach(close)
        clients.clear()
    }

    private companion object {
        const val LOAD_FACTOR = 0.75f
    }
}
