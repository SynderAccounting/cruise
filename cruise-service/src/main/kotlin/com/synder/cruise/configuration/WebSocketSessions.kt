package com.synder.cruise.configuration

import com.synder.cruise.security.service.MemberAccessLost
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import mu.KotlinLogging
import org.springframework.context.event.EventListener
import org.springframework.messaging.simp.SimpMessageHeaderAccessor
import org.springframework.scheduling.annotation.Async
import org.springframework.stereotype.Component
import org.springframework.transaction.event.TransactionalEventListener
import org.springframework.web.socket.CloseStatus
import org.springframework.web.socket.WebSocketHandler
import org.springframework.web.socket.WebSocketSession
import org.springframework.web.socket.handler.WebSocketHandlerDecorator
import org.springframework.web.socket.handler.WebSocketHandlerDecoratorFactory
import org.springframework.web.socket.messaging.SessionConnectedEvent

private val logger = KotlinLogging.logger {}

/**
 * The open WebSocket sessions, by the person each one's STOMP CONNECT authenticated, so that someone who loses access stops
 * receiving at once. A SUBSCRIBE is judged when it is made ([com.synder.cruise.security.StompAuthenticationInterceptor]),
 * and one made before a manager took a project away, dropped MANAGER, or disabled or deleted the account would otherwise
 * go on streaming. Closing the session ends every subscription on it; the browser's client connects again and subscribes
 * anew, and each SUBSCRIBE is judged as things are now.
 *
 * The person comes from the CONNECT, not the handshake: a browser's handshake carries no token, so the session's own
 * principal is not the person — [SessionConnectedEvent] names them.
 */
@Component
class WebSocketSessions : WebSocketHandlerDecoratorFactory {
    /** Session id → its socket and the name of the person its CONNECT authenticated (null until the CONNECTED event). */
    private val open = ConcurrentHashMap<String, Entry>()

    override fun decorate(handler: WebSocketHandler): WebSocketHandler =
        object : WebSocketHandlerDecorator(handler) {
            override fun afterConnectionEstablished(session: WebSocketSession) {
                open[session.id] = Entry(session, email = null)
                super.afterConnectionEstablished(session)
            }

            override fun afterConnectionClosed(
                session: WebSocketSession,
                closeStatus: CloseStatus,
            ) {
                open.remove(session.id)
                super.afterConnectionClosed(session, closeStatus)
            }
        }

    @EventListener
    fun connected(event: SessionConnectedEvent) {
        val sessionId = SimpMessageHeaderAccessor.getSessionId(event.message.headers) ?: return
        val name = event.user?.name ?: return
        // computeIfPresent: a socket that closed just as its CONNECT was acknowledged already removed this id, and must stay removed.
        open.computeIfPresent(sessionId) { _, entry -> entry.copy(email = name) }
    }

    /**
     * Closes the person's sessions once the change that cut them off has committed, off the request thread — at once for one
     * published outside a transaction, after a change that committed by itself. On the pool of [AccessLossWorkPool], which
     * never refuses work: the shared one may be full.
     */
    @Async(AccessLossWorkPool.NAME)
    @TransactionalEventListener(fallbackExecution = true)
    fun accessLost(event: MemberAccessLost) {
        try {
            val closed = closeAllOf(event.email)
            if (closed > 0) logger.info { "Closed $closed WebSocket session(s) of ${event.email}: their access changed" }
        } catch (e: Exception) {
            logger.warn(e) { "Closing WebSocket sessions of ${event.email} failed" }
        }
    }

    /** Closes every open session of the person named [email], ignoring case; answers how many it closed. */
    fun closeAllOf(email: String): Int =
        open.values
            .toList()
            .filter { it.email?.equals(email, ignoreCase = true) == true }
            .count { entry ->
                try {
                    entry.session.close(ACCESS_CHANGED)
                    true
                } catch (e: IOException) {
                    logger.warn { "Could not close WebSocket session ${entry.session.id} of $email: ${e.message}" }
                    false
                }
            }

    /** One open socket, and the person its CONNECT authenticated — null until its [SessionConnectedEvent] names them. */
    private data class Entry(
        val session: WebSocketSession,
        val email: String?,
    )

    companion object {
        /** What a session closed here is closed with: 1008, the policy it was opened under does not hold any more. */
        val ACCESS_CHANGED: CloseStatus = CloseStatus.POLICY_VIOLATION.withReason("Access changed")
    }
}
