package com.synder.cruise.email

import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.springframework.transaction.support.TransactionSynchronizationManager

/** How a message leaves: in the background once sending is on, after the commit, and never by its link in the log unasked. */
class EmailDeliveryTest {
    private val settings: EmailSettings = mock(EmailSettings::class.java)
    private val sent = mutableListOf<Pair<EmailMessage, EmailConfig>>()
    private val transport = EmailSender { message, config -> "250 Ok".also { sent += message to config } }
    private val logged = mutableListOf<String>()

    private val on =
        EmailConfig(
            enabled = true,
            host = "smtp.example.com",
            port = 587,
            security = SmtpSecurity.STARTTLS,
            fromAddress = "hello@example.com",
            fromName = "Cruise",
            replyTo = null,
        )

    private val message =
        EmailMessage(
            to = "kate@acme.example",
            subject = "Reset your Cruise password",
            text = "text",
            html = "<p>html</p>",
            link = "https://cruise.example/reset-password#token=secret-token",
        )

    private fun delivery(
        executor: Executor = Executor { it.run() },
        linksInLog: Boolean = false,
    ) = EmailDelivery(settings, transport, executor, linksInLog) { logged += it }

    @AfterEach
    fun noTransaction() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) TransactionSynchronizationManager.clearSynchronization()
    }

    @Test
    fun `with sending on, a message goes out through the transport with the settings of the moment`() {
        `when`(settings.current()).thenReturn(on)

        delivery().send(message)

        assertThat(sent).containsExactly(message to on)
        assertThat(logged).isEmpty()
    }

    @Test
    fun `with sending off, nothing goes out and one line says so - without the link unless it is asked for`() {
        `when`(settings.current()).thenReturn(on.copy(enabled = false))

        delivery(linksInLog = false).send(message)
        `when`(settings.current()).thenReturn(on.copy(host = null))
        delivery(linksInLog = false).send(message)

        assertThat(sent).isEmpty()
        assertThat(logged).containsExactly(
            "Email to kate@acme.example not sent: email delivery is off",
            "Email to kate@acme.example not sent: email delivery is off (No SMTP host is set)",
        )
    }

    @Test
    fun `with the links asked for, the line carries the link, so it can be followed`() {
        `when`(settings.current()).thenReturn(on.copy(enabled = false))

        delivery(linksInLog = true).send(message)

        assertThat(logged.single()).endsWith(" — its link: https://cruise.example/reset-password#token=secret-token")
    }

    @Test
    fun `a message waits for the commit, so a rolled-back link never goes out`() {
        `when`(settings.current()).thenReturn(on)
        TransactionSynchronizationManager.initSynchronization()

        delivery().send(message)

        assertThat(sent).describedAs("before the commit").isEmpty()
        TransactionSynchronizationManager.getSynchronizations().forEach { it.afterCommit() }
        assertThat(sent).containsExactly(message to on)
    }

    @Test
    fun `a full queue drops the message instead of holding the request, and a failing server is only logged`() {
        `when`(settings.current()).thenReturn(on)

        delivery(executor = { throw RejectedExecutionException("full") }).send(message)
        val failing = EmailDelivery(settings, { _, _ -> error("535 Authentication Credentials Invalid") }, Executor { it.run() }, false) {}
        failing.send(message)

        assertThat(sent).isEmpty()
    }

    @Test
    fun `the bounded executor runs two messages at once and keeps a hundred waiting`() {
        val executor = EmailDelivery.boundedExecutor()
        try {
            assertThat(executor.corePoolSize).isEqualTo(2)
            assertThat(executor.maximumPoolSize).isEqualTo(2)
            assertThat(executor.queue.remainingCapacity()).isEqualTo(100)
        } finally {
            executor.shutdown()
        }
    }
}
