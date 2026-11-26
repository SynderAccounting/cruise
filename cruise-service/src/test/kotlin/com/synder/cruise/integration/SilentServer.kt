package com.synder.cruise.integration

import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList

/**
 * A server that accepts every connection and never answers — no status line, no header, not a byte. What a hung Jira,
 * GitHub or Figma looks like from the portal: the connection is fine, and the answer never comes.
 */
internal class SilentServer : AutoCloseable {
    private val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    private val connections = CopyOnWriteArrayList<Socket>()

    init {
        Thread {
            while (!server.isClosed) {
                runCatching { connections += server.accept() }
            }
        }.apply {
            name = "silent-server"
            isDaemon = true
            start()
        }
    }

    val url: String get() = "http://127.0.0.1:${server.localPort}"

    /** How many connections it has taken so far. */
    val accepted: Int get() = connections.size

    override fun close() {
        server.close()
        connections.forEach { runCatching { it.close() } }
    }
}
