package com.synder.cruise.email

import com.synder.cruise.integration.HttpTimeouts
import com.synder.cruise.integration.IntegrationHttp
import jakarta.activation.DataHandler
import jakarta.mail.Address
import jakarta.mail.Message
import jakarta.mail.Part
import jakarta.mail.internet.InternetAddress
import jakarta.mail.internet.MimeBodyPart
import jakarta.mail.internet.MimeMessage
import jakarta.mail.internet.MimeMultipart
import jakarta.mail.util.ByteArrayDataSource
import java.util.Date
import java.util.Properties
import org.eclipse.angus.mail.smtp.SMTPTransport
import org.springframework.mail.javamail.JavaMailSenderImpl
import org.springframework.stereotype.Component

/**
 * SMTP through Spring's [JavaMailSenderImpl] (spring-boot-starter-mail; no provider's SDK — whichever provider the
 * settings name is reached at its SMTP endpoint like any server). Built from the settings a message goes out with
 * ([EmailConfig]), and built again only when the connection they describe changes — the server, its security, the
 * credentials, or the platform's HTTP timeouts it shares ([IntegrationHttp.timeouts]) — as [IntegrationHttp]'s request
 * factory is: a change on the Server tab applies to the next message, no restart.
 *
 * Never in plain text: STARTTLS is required — a server that does not offer it is refused before anything is sent — or TLS
 * from the first byte; the server's certificate must name its host either way. A message is `multipart/alternative` (plain
 * text and HTML), from the configured sender and name, with Reply-To when one is set and `Auto-Submitted: auto-generated`.
 * HTML that shows the logo ([EmailLayout.LOGO_CID]) goes as `multipart/related`: the HTML and the logo as an inline PNG.
 */
@Component
class SmtpEmailSender(
    private val http: IntegrationHttp,
) : EmailSender {
    /**
     * Everything a connection to the server is made of: what decides whether the mail sender is built again. As text, its
     * user name and password are masked ([masked]).
     */
    internal data class Connection(
        val host: String,
        val port: Int,
        val security: SmtpSecurity,
        val username: String?,
        val password: String?,
        val timeouts: HttpTimeouts,
    ) {
        override fun toString(): String =
            "Connection(host=$host, port=$port, security=$security, username=${masked(username)}, password=${masked(password)}, " +
                "timeouts=$timeouts)"
    }

    private class Built(
        val connection: Connection,
        val sender: ReplyingMailSender,
    )

    @Volatile private var built: Built? = null

    override fun send(
        message: EmailMessage,
        config: EmailConfig,
    ): String {
        config.missing()?.let { throw IllegalStateException("$it — set up Settings → Server → Email") }
        val sender = senderFor(Connection(config.host!!, config.port!!, config.security!!, config.username, config.password, http.timeouts()))
        return sender.sendForReply(mimeMessage(sender.createMimeMessage(), message, config))
    }

    /** The mail sender of [connection]: the one built last while the connection is the same, else a new one. */
    internal fun senderFor(connection: Connection): ReplyingMailSender =
        built?.takeIf { it.connection == connection }?.sender
            ?: synchronized(this) {
                built?.takeIf { it.connection == connection }?.sender
                    ?: ReplyingMailSender(connection).also { built = Built(connection, it) }
            }

    /** A [JavaMailSenderImpl] that sends one message on its own transport, to answer the server's last reply ("250 Ok …"). */
    internal class ReplyingMailSender(
        connection: Connection,
    ) : JavaMailSenderImpl() {
        init {
            host = connection.host
            port = connection.port
            username = connection.username
            password = connection.password
            defaultEncoding = Charsets.UTF_8.name()
            javaMailProperties = properties(connection.security, authenticated = connection.username != null, connection.timeouts)
        }

        fun sendForReply(message: MimeMessage): String {
            message.saveChanges()
            val transport = connectTransport()
            try {
                transport.sendMessage(message, message.allRecipients)
                return (transport as? SMTPTransport)?.lastServerResponse?.trim().orEmpty()
            } finally {
                transport.close()
            }
        }
    }

    companion object {
        /** Jakarta Mail's properties of an SMTP connection secured by [security], signing in when [authenticated], under [timeouts]. */
        fun properties(
            security: SmtpSecurity,
            authenticated: Boolean,
            timeouts: HttpTimeouts,
        ): Properties =
            Properties().apply {
                setProperty("mail.transport.protocol", "smtp")
                setProperty("mail.smtp.auth", authenticated.toString())
                setProperty("mail.smtp.connectiontimeout", timeouts.connect.toMillis().toString())
                setProperty("mail.smtp.timeout", timeouts.read.toMillis().toString())
                setProperty("mail.smtp.writetimeout", timeouts.read.toMillis().toString())
                setProperty("mail.smtp.ssl.checkserveridentity", "true")
                when (security) {
                    SmtpSecurity.STARTTLS -> {
                        setProperty("mail.smtp.starttls.enable", "true")
                        setProperty("mail.smtp.starttls.required", "true")
                    }
                    SmtpSecurity.TLS -> setProperty("mail.smtp.ssl.enable", "true")
                }
            }

        /**
         * [mime] made into [message] from [config]'s sender: the headers, and the plain and HTML bodies as alternatives — the
         * HTML beside its logo when it shows one.
         */
        fun mimeMessage(
            mime: MimeMessage,
            message: EmailMessage,
            config: EmailConfig,
        ): MimeMessage {
            val from = requireNotNull(config.fromAddress) { "No sender address is set" }
            mime.setFrom(InternetAddress(from, config.fromName, Charsets.UTF_8.name()))
            mime.setRecipients(Message.RecipientType.TO, arrayOf<Address>(InternetAddress(message.to, true)))
            config.replyTo?.let { mime.replyTo = arrayOf<Address>(InternetAddress(it, true)) }
            mime.setSubject(message.subject, Charsets.UTF_8.name())
            mime.setHeader("Auto-Submitted", "auto-generated")
            mime.sentDate = Date()
            val text = MimeBodyPart().apply { setText(message.text, Charsets.UTF_8.name()) }
            val html = MimeBodyPart().apply { setContent(message.html, "text/html; charset=UTF-8") }
            val shown =
                if ("cid:${EmailLayout.LOGO_CID}" in message.html) {
                    MimeBodyPart().apply { setContent(MimeMultipart("related", html, logoPart())) }
                } else {
                    html
                }
            mime.setContent(MimeMultipart("alternative", text, shown))
            return mime
        }

        /** The logo's PNG, read from the classpath once. */
        private val LOGO: ByteArray by lazy {
            checkNotNull(SmtpEmailSender::class.java.getResourceAsStream(EmailLayout.LOGO_RESOURCE)) {
                "${EmailLayout.LOGO_RESOURCE} is missing from the build"
            }.use { it.readBytes() }
        }

        /** The logo as the HTML's inline image: `Content-ID: <cruise-logo>`, shown in place, never fetched. */
        private fun logoPart(): MimeBodyPart =
            MimeBodyPart().apply {
                dataHandler = DataHandler(ByteArrayDataSource(LOGO, "image/png"))
                contentID = "<${EmailLayout.LOGO_CID}>"
                disposition = Part.INLINE
                fileName = "${EmailLayout.LOGO_CID}.png"
            }
    }
}
