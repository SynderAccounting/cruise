package com.synder.cruise.email

import java.time.Duration
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList
import org.springframework.context.annotation.Primary
import org.springframework.stereotype.Component

/**
 * The transport of every test context: a message "sent" is kept here with the settings it went out with, and
 * never leaves the machine. Primary, so [EmailDelivery] and "Send test email" reach it rather than SMTP; a component under
 * `src/test`, so every test context has it and none is made for it.
 */
@Component
@Primary
class CapturingEmailSender : EmailSender {
    /** A message as it was handed to the transport, with the settings it went out with. */
    data class Sent(
        val message: EmailMessage,
        val config: EmailConfig,
    )

    private val sent = CopyOnWriteArrayList<Sent>()

    override fun send(
        message: EmailMessage,
        config: EmailConfig,
    ): String {
        sent += Sent(message, config)
        return REPLY
    }

    /** What was sent to [address] so far, oldest first. */
    fun sentTo(address: String): List<Sent> = sent.filter { it.message.to.equals(address, ignoreCase = true) }

    /** Waits up to [within] for [count] messages to [address] — they leave on the sending threads — and answers them all. */
    fun awaitSentTo(
        address: String,
        count: Int = 1,
        within: Duration = Duration.ofSeconds(10),
    ): List<Sent> {
        val deadline = Instant.now().plus(within)
        while (sentTo(address).size < count && Instant.now().isBefore(deadline)) Thread.sleep(POLL_MS)
        return sentTo(address)
    }

    /** Forgets what was sent to [address]. */
    fun forget(address: String) {
        sent.removeIf { it.message.to.equals(address, ignoreCase = true) }
    }

    companion object {
        const val REPLY = "250 2.0.0 Ok: captured"
        private const val POLL_MS = 20L
    }
}
