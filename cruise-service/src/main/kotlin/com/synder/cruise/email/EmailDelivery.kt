package com.synder.cruise.email

import jakarta.annotation.PreDestroy
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import mu.KotlinLogging
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager

private val logger = KotlinLogging.logger {}

/**
 * How the portal's own messages leave. In the background, never on the request: an SMTP server that
 * stalls slows no answer, and the answer never tells whether an address has an account. [THREADS] threads and [QUEUED]
 * waiting; a message that finds the queue full is dropped with a WARN (its person can press Resend). A message is handed
 * over once the request's transaction commits — a link whose token was rolled back never goes out.
 *
 * While sending is switched off or not set up, nothing goes out and one INFO line says so — with the link itself only
 * when `cruise.email.log-links` is true ([linksInLog]): an explicit opt-in, false unless set, which no server sets and no
 * profile name turns on. A developer who wants to follow the links of a portal with no email set up
 * sets it in their own `application-dev.yml`, which stays local. The token is logged nowhere else. "Send test email" is
 * the one message sent on the caller's thread ([sendNow]).
 */
@Component
class EmailDelivery(
    private val settings: EmailSettings,
    private val sender: EmailSender,
    private val executor: Executor,
    private val linksInLog: Boolean,
    private val info: (String) -> Unit,
) {
    /** The one Spring uses: the bounded executor, reports to the log — a message's link only with `cruise.email.log-links`. */
    @Autowired
    constructor(
        settings: EmailSettings,
        sender: EmailSender,
        @Value("\${cruise.email.log-links:false}") linksInLog: Boolean,
    ) : this(settings, sender, boundedExecutor(), linksInLog, { message -> logger.info { message } })

    /** Sends [message] in the background — after the current transaction commits, at once outside one — if sending is on. */
    fun send(message: EmailMessage) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) return handOver(message)
        TransactionSynchronizationManager.registerSynchronization(
            object : TransactionSynchronization {
                override fun afterCommit() = handOver(message)
            },
        )
    }

    /** Sends [message] on this thread through [config], whether sending is switched on or not; answers the server's last reply. */
    fun sendNow(
        message: EmailMessage,
        config: EmailConfig,
    ): String = sender.send(message, config)

    private fun handOver(message: EmailMessage) {
        val config = settings.current()
        if (!config.delivering) {
            val why = config.missing()?.let { " ($it)" }.orEmpty()
            val link =
                message.link
                    ?.takeIf { linksInLog }
                    ?.let { " — its link: $it" }
                    .orEmpty()
            info("Email to ${message.to} not sent: email delivery is off$why$link")
            return
        }
        try {
            executor.execute { deliver(message, config) }
        } catch (_: RejectedExecutionException) {
            logger.warn { "Email to ${message.to} (\"${message.subject}\") not sent: the sending queue is full" }
        }
    }

    private fun deliver(
        message: EmailMessage,
        config: EmailConfig,
    ) {
        try {
            val reply = sender.send(message, config)
            logger.info { "Email to ${message.to} (\"${message.subject}\") sent: $reply" }
        } catch (e: Exception) {
            logger.warn { "Email to ${message.to} (\"${message.subject}\") not sent: ${e.message}" }
        }
    }

    @PreDestroy
    fun stop() {
        (executor as? ExecutorService)?.shutdown()
    }

    companion object {
        const val THREADS = 2
        const val QUEUED = 100

        /** [THREADS] daemon threads named `email-N`, [QUEUED] messages waiting; one more is refused, not queued. */
        fun boundedExecutor(): ThreadPoolExecutor =
            ThreadPoolExecutor(
                THREADS,
                THREADS,
                0,
                TimeUnit.MILLISECONDS,
                ArrayBlockingQueue(QUEUED),
                Thread
                    .ofPlatform()
                    .name("email-", 1)
                    .daemon()
                    .factory(),
                ThreadPoolExecutor.AbortPolicy(),
            )
    }
}
