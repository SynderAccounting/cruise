package com.synder.cruise.integration

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class ConnectionClientsTest {
    private class Client(
        val connection: String,
    )

    private val closed = mutableListOf<String>()
    private val clients = ConnectionClients<String, Client>(capacity = 2) { closed += it.connection }

    @Test
    fun `each connection keeps its own client while it is used`() {
        val a = clients.get("a", ::Client)
        val b = clients.get("b", ::Client)

        assertThat(clients.get("a") { error("built again") }).isSameAs(a)
        assertThat(clients.get("b") { error("built again") }).isSameAs(b)
        assertThat(closed).isEmpty()
    }

    @Test
    fun `past its capacity the client used longest ago is closed`() {
        clients.get("a", ::Client)
        clients.get("b", ::Client)
        clients.get("a") { error("built again") }

        clients.get("c", ::Client)

        assertThat(closed).containsExactly("b")
        assertThat(clients.get("b", ::Client).connection).isEqualTo("b")
    }

    @Test
    fun `every client kept is closed as the application stops`() {
        clients.get("a", ::Client)
        clients.get("b", ::Client)

        clients.closeAll()

        assertThat(closed).containsExactlyInAnyOrder("a", "b")
    }
}
