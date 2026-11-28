package com.synder.cruise.security

import com.synder.cruise.configuration.ProjectTopics
import com.synder.cruise.delivery.service.ChatVisibility
import com.synder.cruise.security.jwt.AccessTokenAuthenticator
import com.synder.cruise.tenancy.TenantAuthorities
import com.synder.cruise.tenancy.TenantContext
import com.synder.cruise.tenancy.service.AccessDecision
import com.synder.cruise.tenancy.service.TenantAccessService
import mu.KotlinLogging
import org.springframework.http.HttpHeaders
import org.springframework.messaging.Message
import org.springframework.messaging.MessageChannel
import org.springframework.messaging.MessageDeliveryException
import org.springframework.messaging.simp.SimpMessageHeaderAccessor
import org.springframework.messaging.simp.SimpMessageType
import org.springframework.messaging.simp.stomp.StompHeaderAccessor
import org.springframework.messaging.support.ChannelInterceptor
import org.springframework.messaging.support.MessageHeaderAccessor
import org.springframework.security.core.Authentication
import org.springframework.security.core.userdetails.UserDetails
import org.springframework.stereotype.Component
import org.springframework.util.AntPathMatcher

private val logger = KotlinLogging.logger {}

/**
 * Who a WebSocket session is, and what it may do.
 *
 * A browser's WebSocket cannot send an Authorization header, so `/ws` lets every handshake through and the STOMP CONNECT
 * frame presents the access token, held to the API's rule ([AccessTokenAuthenticator]). No token, a refresh token or a
 * disabled user is refused (an ERROR frame and a closed socket). A session cookie on the handshake never decides who the
 * session is; only the token does.
 *
 * SUBSCRIBE needs an authenticated user, read again on every SUBSCRIBE as on every HTTP request, so a user disabled since
 * the CONNECT follows nothing new and roles are current. A topic is held to its data's HTTP rule: it lives under a project
 * ([ProjectTopics]) the person must reach ([TenantAccessService]), and a chat's replies go only to whom [ChatVisibility] lets see
 * the chat. A topic not spelled as the server writes it, or a pattern (the broker would match it against every topic), is
 * refused.
 *
 * No client may SEND: only the server publishes, on the broker's own channel this never sees, and the broker would relay a
 * client's message to every subscriber of its destination (words in a task's log or a chat, on everybody's screen). Frames
 * that end a session pass from anyone, or the broker would keep subscriptions nobody could drop.
 */
@Component
class StompAuthenticationInterceptor(
    private val accessTokens: AccessTokenAuthenticator,
    private val chatVisibility: ChatVisibility,
    private val tenantAccessService: TenantAccessService,
) : ChannelInterceptor {
    override fun preSend(
        message: Message<*>,
        channel: MessageChannel,
    ): Message<*> {
        when (SimpMessageHeaderAccessor.getMessageType(message.headers)) {
            // CONNECT, or STOMP: STOMP 1.2's other name for it.
            SimpMessageType.CONNECT -> connect(message)
            SimpMessageType.SUBSCRIBE -> subscribe(message)
            // A SEND frame arrives as a MESSAGE.
            SimpMessageType.MESSAGE -> throw refused(message, ACCESS_DENIED)
            else -> Unit
        }
        return message
    }

    private fun connect(message: Message<*>) {
        val accessor =
            MessageHeaderAccessor.getAccessor(message, StompHeaderAccessor::class.java)
                ?: throw refused(message, AUTHENTICATION_REQUIRED)
        val authentication =
            try {
                accessTokens.authenticate(accessor.getFirstNativeHeader(HttpHeaders.AUTHORIZATION))
            } catch (ex: Exception) {
                // Fail shut, as over HTTP: a user who cannot be checked (the database failing, say) is not let in.
                logger.warn { "Could not check the user of a WebSocket CONNECT, so it is refused: ${ex.message}" }
                null
            }
        accessor.user = authentication ?: throw refused(message, AUTHENTICATION_REQUIRED)
    }

    private fun subscribe(message: Message<*>) {
        val connected = SimpMessageHeaderAccessor.getUser(message.headers) as? Authentication
        if (connected?.isAuthenticated != true) throw refused(message, AUTHENTICATION_REQUIRED)
        val user = currentUser(connected) ?: throw refused(message, AUTHENTICATION_REQUIRED)
        val destination = SimpMessageHeaderAccessor.getDestination(message.headers)
        val mayFollow =
            try {
                mayFollow(user, destination)
            } catch (ex: Exception) {
                // Fail shut, as with a CONNECT.
                logger.warn { "Could not check whether ${user.username} may follow $destination, so it is refused: ${ex.message}" }
                false
            }
        if (!mayFollow) throw refused(message, ACCESS_DENIED)
    }

    /**
     * The session's user as the portal has them now; null when deleted, disabled, unreadable, or their credentials changed
     * since the CONNECT's token was made (a password reset ends the session).
     */
    private fun currentUser(connected: Authentication): UserDetails? =
        try {
            accessTokens.enabledUser(connected.name)?.takeIf { accessTokens.stillStands(connected, it) }
        } catch (ex: Exception) {
            // Fail shut, as with a CONNECT.
            logger.warn { "Could not check the user of a WebSocket SUBSCRIBE, so it is refused: ${ex.message}" }
            null
        }

    private fun mayFollow(
        user: UserDetails,
        destination: String?,
    ): Boolean {
        if (destination == null || DESTINATIONS.isPattern(destination)) return false
        val topic = ProjectTopics.parse(destination) ?: return false
        val grant =
            (tenantAccessService.decide(user.username, topic.projectId.toString()) as? AccessDecision.Granted)
                ?.grant
                // Asked by id, which a key may also spell: only the topic's own project counts.
                ?.takeIf { it.tenant?.projectId == topic.projectId }
                ?: return false
        val chatId = topic.chatId ?: return true
        val viewer = TenantAuthorities.authentication(user, grant)
        // Reads the chat as the topic's project; the thread's previous tenant is restored for its next frame.
        return TenantContext.run(grant.tenant) { chatVisibility.isVisible(chatId, viewer) }
    }

    /** Thrown from here, its [reason] is what the client's ERROR frame says. */
    private fun refused(
        message: Message<*>,
        reason: String,
    ) = MessageDeliveryException(message, reason)

    private companion object {
        // The same words as the API's 401 and 403.
        const val AUTHENTICATION_REQUIRED = "Authentication required"
        const val ACCESS_DENIED = "Access denied"

        /** What the broker's subscription registry tells a pattern by. */
        val DESTINATIONS = AntPathMatcher()
    }
}
