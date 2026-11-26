package com.synder.cruise.security

import com.synder.cruise.tenancy.TenantContext
import java.lang.reflect.Type
import java.net.URI
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import org.awaitility.Awaitility.await
import org.springframework.messaging.converter.StringMessageConverter
import org.springframework.messaging.simp.stomp.ConnectionLostException
import org.springframework.messaging.simp.stomp.StompFrameHandler
import org.springframework.messaging.simp.stomp.StompHeaders
import org.springframework.messaging.simp.stomp.StompSession
import org.springframework.messaging.simp.stomp.StompSessionHandlerAdapter
import org.springframework.web.socket.client.standard.StandardWebSocketClient
import org.springframework.web.socket.messaging.WebSocketStompClient

/** What [StompTestClient.refusal] reads when the server closed the socket with no ERROR frame. */
internal const val CLOSED_WITHOUT_ERROR_FRAME = "(the socket closed with no ERROR frame)"

/**
 * A STOMP client of a real server's `/ws` at [url], as the browser is one, its CONNECT carrying [authorization]: its
 * [session] once the server accepted the CONNECT, null if it refused it, and whatever ERROR frame the server ends it with,
 * then or later. Only a real server says what a WebSocket session may do, so the tests of that talk to one through this.
 */
internal class StompTestClient(
    url: URI,
    authorization: String?,
) {
    private val error = CompletableFuture<String?>()

    private val closed = CompletableFuture<Unit>()

    val session: StompSession?

    init {
        val handler =
            object : StompSessionHandlerAdapter() {
                // An ERROR frame comes to the session's own handler, whether it refuses the CONNECT or a later frame.
                override fun handleFrame(
                    headers: StompHeaders,
                    payload: Any?,
                ) {
                    error.complete(headers.getFirst("message"))
                }

                // So does the server closing the socket, as a lost connection.
                override fun handleTransportError(
                    session: StompSession,
                    exception: Throwable,
                ) {
                    if (exception is ConnectionLostException) closed.complete(Unit)
                }
            }
        val connectHeaders = StompHeaders().apply { authorization?.let { set("Authorization", it) } }
        session =
            try {
                STOMP.connectAsync(url, null, connectHeaders, handler).get(5, TimeUnit.SECONDS)
            } catch (e: ExecutionException) {
                null
            }
    }

    /**
     * Why the server ended this client: the message of the ERROR frame it ended it with, [CLOSED_WITHOUT_ERROR_FRAME]
     * if only the socket's closing came, null if the server ended nothing. Spring writes the ERROR frame and closes
     * the socket at once, and the close drops a frame that has to wait for another write to the session: a frame
     * refused right after the CONNECT does, when the thread that wrote the CONNECTED has not let go of the session
     * yet. A refused CONNECT has nothing to wait for.
     */
    fun refusal(): String? =
        try {
            CompletableFuture.anyOf(error, closed).get(5, TimeUnit.SECONDS)
            if (error.isDone) error.join() else CLOSED_WITHOUT_ERROR_FRAME
        } catch (e: TimeoutException) {
            null
        }

    /** Subscribes to [destination]; what arrives there is collected in the list returned. */
    fun follow(destination: String): List<Any?> {
        val received = CopyOnWriteArrayList<Any?>()
        requireNotNull(session).subscribe(
            destination,
            object : StompFrameHandler {
                override fun getPayloadType(headers: StompHeaders): Type = String::class.java

                override fun handleFrame(
                    headers: StompHeaders,
                    payload: Any?,
                ) {
                    received.add(payload)
                }
            },
        )
        return received
    }

    private companion object {
        /** STOMP over a plain WebSocket, payloads as text, no heartbeats. */
        val STOMP =
            WebSocketStompClient(StandardWebSocketClient()).apply {
                messageConverter = StringMessageConverter()
                defaultHeartbeat = longArrayOf(0, 0)
            }
    }
}

/** [publish]es over and over until [received] has something: the broker confirms no subscription, so this is how. */
internal fun untilLive(
    received: List<Any?>,
    publish: () -> Unit,
) {
    // Awaitility polls on a thread of its own: [publish] runs there as the caller's tenant, as the caller would run it.
    val caller = TenantContext.snapshot()
    await().atMost(Duration.ofSeconds(5)).until {
        TenantContext.runAs(caller) { publish() }
        received.isNotEmpty()
    }
}
