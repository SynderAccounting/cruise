package com.synder.cruise.configuration

import com.synder.cruise.security.service.MemberAccessLost
import java.io.IOException
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.Mockito.doThrow
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.springframework.messaging.simp.SimpMessageHeaderAccessor
import org.springframework.messaging.simp.SimpMessageType
import org.springframework.messaging.support.MessageBuilder
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.web.socket.CloseStatus
import org.springframework.web.socket.WebSocketHandler
import org.springframework.web.socket.WebSocketSession
import org.springframework.web.socket.messaging.SessionConnectedEvent

class WebSocketSessionsTest {
    private val sessions = WebSocketSessions()
    private val handler = sessions.decorate(mock(WebSocketHandler::class.java))

    @Test
    fun `closes every open session of the person, whatever the case of their email, and nobody else's`() {
        val first = connected("s1", "dev@acme.example")
        val second = connected("s2", "DEV@acme.example")
        val other = connected("s3", "boss@acme.example")

        assertThat(sessions.closeAllOf("dev@acme.example")).isEqualTo(2)

        verify(first).close(WebSocketSessions.ACCESS_CHANGED)
        verify(second).close(WebSocketSessions.ACCESS_CHANGED)
        verify(other, never()).close(WebSocketSessions.ACCESS_CHANGED)
    }

    @Test
    fun `access lost closes the person's sessions`() {
        val session = connected("s1", "dev@acme.example")

        sessions.accessLost(MemberAccessLost("dev@acme.example"))

        verify(session).close(WebSocketSessions.ACCESS_CHANGED)
    }

    @Test
    fun `a session that closed is forgotten`() {
        val session = connected("s1", "dev@acme.example")
        handler.afterConnectionClosed(session, CloseStatus.NORMAL)

        assertThat(sessions.closeAllOf("dev@acme.example")).isZero()
        verify(session, never()).close(WebSocketSessions.ACCESS_CHANGED)
    }

    @Test
    fun `a session whose CONNECT named nobody is nobody's to close`() {
        val session = connected("s1", null)

        assertThat(sessions.closeAllOf("dev@acme.example")).isZero()
        verify(session, never()).close(WebSocketSessions.ACCESS_CHANGED)
    }

    @Test
    fun `a session that fails to close does not stop the others`() {
        val failing = connected("s1", "dev@acme.example")
        doThrow(IOException("gone")).`when`(failing).close(WebSocketSessions.ACCESS_CHANGED)
        val fine = connected("s2", "dev@acme.example")

        assertThat(sessions.closeAllOf("dev@acme.example")).isEqualTo(1)
        verify(fine).close(WebSocketSessions.ACCESS_CHANGED)
    }

    @Test
    fun `a CONNECTED event arriving after the socket closed leaves no entry to re-add`() {
        val session = mock(WebSocketSession::class.java)
        `when`(session.id).thenReturn("s1")
        handler.afterConnectionEstablished(session)
        handler.afterConnectionClosed(session, CloseStatus.NORMAL)

        val headers = SimpMessageHeaderAccessor.create(SimpMessageType.CONNECT_ACK).apply { sessionId = "s1" }
        val user = UsernamePasswordAuthenticationToken("dev@acme.example", null)
        sessions.connected(SessionConnectedEvent(this, MessageBuilder.createMessage(ByteArray(0), headers.messageHeaders), user))

        assertThat(sessions.closeAllOf("dev@acme.example")).isZero()
        verify(session, never()).close(WebSocketSessions.ACCESS_CHANGED)
    }

    /** A session the server opened, whose STOMP CONNECT authenticated [person] (nobody for null). */
    private fun connected(
        id: String,
        person: String?,
    ): WebSocketSession {
        val session = mock(WebSocketSession::class.java)
        `when`(session.id).thenReturn(id)
        handler.afterConnectionEstablished(session)
        val headers = SimpMessageHeaderAccessor.create(SimpMessageType.CONNECT_ACK).apply { sessionId = id }
        val user = person?.let { UsernamePasswordAuthenticationToken(it, null) }
        sessions.connected(SessionConnectedEvent(this, MessageBuilder.createMessage(ByteArray(0), headers.messageHeaders), user))
        return session
    }
}
