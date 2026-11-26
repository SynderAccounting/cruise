package com.synder.cruise.configuration

import com.synder.cruise.security.StompAuthenticationInterceptor
import org.springframework.context.annotation.Configuration
import org.springframework.messaging.simp.config.ChannelRegistration
import org.springframework.messaging.simp.config.MessageBrokerRegistry
import org.springframework.web.socket.config.annotation.EnableWebSocketMessageBroker
import org.springframework.web.socket.config.annotation.StompEndpointRegistry
import org.springframework.web.socket.config.annotation.WebSocketMessageBrokerConfigurer
import org.springframework.web.socket.config.annotation.WebSocketTransportRegistration

@Configuration
@EnableWebSocketMessageBroker
class WebSocketConfig(
    private val stompAuthentication: StompAuthenticationInterceptor,
    private val corsOrigins: CorsOrigins,
    private val sessions: WebSocketSessions,
) : WebSocketMessageBrokerConfigurer {
    override fun configureMessageBroker(registry: MessageBrokerRegistry) {
        registry.enableSimpleBroker("/topic")
        registry.setApplicationDestinationPrefixes("/app")
    }

    override fun registerStompEndpoints(registry: StompEndpointRegistry) {
        registry
            .addEndpoint("/ws")
            .setAllowedOrigins(*corsOrigins.list.toTypedArray())
    }

    /** Who a session is, and whether it may subscribe or send, is decided frame by frame: the handshake is open to all. */
    override fun configureClientInboundChannel(registration: ChannelRegistration) {
        registration.interceptors(stompAuthentication)
    }

    /** Every session is known by its person, so one who loses access is cut off at once ([WebSocketSessions]). */
    override fun configureWebSocketTransport(registry: WebSocketTransportRegistration) {
        registry.addDecoratorFactory(sessions)
    }
}
