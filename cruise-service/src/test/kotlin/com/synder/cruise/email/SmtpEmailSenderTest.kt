package com.synder.cruise.email

import com.synder.cruise.integration.HttpTimeouts
import com.synder.cruise.integration.unguardedHttp
import jakarta.mail.Part
import jakarta.mail.Session
import jakarta.mail.internet.MimeBodyPart
import jakarta.mail.internet.MimeMessage
import jakarta.mail.internet.MimeMultipart
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.time.Duration
import java.util.Properties
import java.util.concurrent.CopyOnWriteArrayList
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

/** SMTP as the portal speaks it: never in plain text, rebuilt only on a change, one message's shape. */
class SmtpEmailSenderTest {
    private val sender = SmtpEmailSender(unguardedHttp())
    private val timeouts = HttpTimeouts(connect = Duration.ofSeconds(10), read = Duration.ofSeconds(120))

    private fun config(
        host: String = "smtp.example.com",
        port: Int = 587,
        security: SmtpSecurity = SmtpSecurity.STARTTLS,
        replyTo: String? = null,
    ) = EmailConfig(
        enabled = true,
        host = host,
        port = port,
        security = security,
        username = "smtp-user",
        password = "smtp-password",
        fromAddress = "hello@example.com",
        fromName = "Cruise",
        replyTo = replyTo,
    )

    private val message =
        EmailMessage(
            to = "kate@acme.example",
            subject = "Confirm your email for Cruise",
            text = "Hello Kate,\nhttps://cruise.example/verify-email#token=abc",
            html = "<p>Hello Kate,</p>",
            link = "https://cruise.example/verify-email#token=abc",
        )

    @Test
    fun `STARTTLS is required, never only tried, and the server's certificate must name it`() {
        val properties = SmtpEmailSender.properties(SmtpSecurity.STARTTLS, authenticated = true, timeouts)

        assertThat(properties.getProperty("mail.smtp.starttls.enable")).isEqualTo("true")
        assertThat(properties.getProperty("mail.smtp.starttls.required")).isEqualTo("true")
        assertThat(properties.getProperty("mail.smtp.ssl.enable")).isNull()
        assertThat(properties.getProperty("mail.smtp.ssl.checkserveridentity")).isEqualTo("true")
        assertThat(properties.getProperty("mail.smtp.auth")).isEqualTo("true")
    }

    @Test
    fun `TLS is TLS from the first byte, and the platform's HTTP limits bound every step`() {
        val properties = SmtpEmailSender.properties(SmtpSecurity.TLS, authenticated = false, timeouts)

        assertThat(properties.getProperty("mail.smtp.ssl.enable")).isEqualTo("true")
        assertThat(properties.getProperty("mail.smtp.starttls.required")).isNull()
        assertThat(properties.getProperty("mail.smtp.auth")).isEqualTo("false")
        assertThat(properties.getProperty("mail.smtp.connectiontimeout")).isEqualTo("10000")
        assertThat(properties.getProperty("mail.smtp.timeout")).isEqualTo("120000")
        assertThat(properties.getProperty("mail.smtp.writetimeout")).isEqualTo("120000")
    }

    @Test
    fun `the mail sender is built again only when the connection changes`() {
        val connection = SmtpEmailSender.Connection("smtp.example.com", 587, SmtpSecurity.STARTTLS, "user", "one", timeouts)

        val first = sender.senderFor(connection)

        assertThat(sender.senderFor(connection.copy())).isSameAs(first)
        assertThat(sender.senderFor(connection.copy(password = "two"))).isNotSameAs(first)
        assertThat(sender.senderFor(connection.copy(timeouts = timeouts.copy(read = Duration.ofSeconds(30))))).isNotSameAs(first)
        assertThat(first.host).isEqualTo("smtp.example.com")
        assertThat(first.port).isEqualTo(587)
    }

    /** A connection written out whole shows no credential. */
    @Test
    fun `a connection as text masks its user name and password`() {
        val connection =
            SmtpEmailSender.Connection("smtp.example.com", 587, SmtpSecurity.STARTTLS, "smtp-user@acme.example", "smtp-api-key", timeouts)

        assertThat(connection.toString()).contains("host=smtp.example.com").doesNotContain("smtp-api-key").doesNotContain("smtp-user@acme.example")
    }

    @Test
    fun `a message is from the sender and its name, replies go where they are set, and it says it is automatic`() {
        // HTML without the logo goes as it is: no related part.
        val mime = SmtpEmailSender.mimeMessage(MimeMessage(Session.getInstance(Properties())), message, config(replyTo = "support@example.com"))
        mime.saveChanges()

        assertThat(mime.getHeader("From").single()).isEqualTo("Cruise <hello@example.com>")
        assertThat(mime.getHeader("To").single()).isEqualTo("kate@acme.example")
        assertThat(mime.getHeader("Reply-To").single()).isEqualTo("support@example.com")
        assertThat(mime.getHeader("Auto-Submitted").single()).isEqualTo("auto-generated")
        assertThat(mime.subject).isEqualTo("Confirm your email for Cruise")
        val body = mime.content as MimeMultipart
        assertThat(body.contentType).startsWith("multipart/alternative")
        assertThat((0 until body.count).map { body.getBodyPart(it).contentType.substringBefore(';') })
            .containsExactly("text/plain", "text/html")
        val raw = ByteArrayOutputStream().also(mime::writeTo).toString()
        assertThat(raw).contains("Hello Kate,").doesNotContain("Bcc:")

        val noReplyTo = SmtpEmailSender.mimeMessage(MimeMessage(Session.getInstance(Properties())), message, config())
        assertThat(noReplyTo.getHeader("Reply-To")).isNull()
    }

    /**
     * The logo travels inside the message, as received: the text, or the HTML beside the PNG it shows by its Content-ID — "Send
     * test email" goes the same way.
     */
    @Test
    fun `a laid-out message is the text or the HTML related to its inline logo`() {
        val messages = EmailMessages("https://cruise.example")
        for (laidOut in listOf(messages.test("admin@acme.example"), messages.verify("kate@acme.example", "abc"))) {
            val sent = SmtpEmailSender.mimeMessage(MimeMessage(Session.getInstance(Properties())), laidOut, config(replyTo = "support@example.com"))
            sent.saveChanges()
            val raw = ByteArrayOutputStream().also(sent::writeTo).toByteArray()
            val received = MimeMessage(Session.getInstance(Properties()), ByteArrayInputStream(raw))

            assertThat(received.getHeader("From").single()).isEqualTo("Cruise <hello@example.com>")
            assertThat(received.getHeader("Reply-To").single()).isEqualTo("support@example.com")
            assertThat(received.getHeader("Auto-Submitted").single()).isEqualTo("auto-generated")
            val alternative = received.content as MimeMultipart
            assertThat(alternative.contentType).startsWith("multipart/alternative")
            assertThat(alternative.count).isEqualTo(2)
            val text = alternative.getBodyPart(0)
            assertThat(text.contentType).startsWith("text/plain").containsIgnoringCase("charset=UTF-8")
            assertThat((text.content as String).replace("\r\n", "\n")).isEqualTo(laidOut.text)

            val related = alternative.getBodyPart(1).content as MimeMultipart
            assertThat(related.contentType).startsWith("multipart/related")
            assertThat(related.count).isEqualTo(2)
            val html = related.getBodyPart(0)
            assertThat(html.contentType).startsWith("text/html").containsIgnoringCase("charset=UTF-8")
            assertThat((html.content as String).replace("\r\n", "\n")).isEqualTo(laidOut.html).contains("src=\"cid:cruise-logo\"")

            val logo = related.getBodyPart(1) as MimeBodyPart
            assertThat(logo.contentType).startsWith("image/png")
            assertThat(logo.contentID).isEqualTo("<cruise-logo>")
            assertThat(logo.disposition).isEqualTo(Part.INLINE)
            assertThat(logo.fileName).isEqualTo("cruise-logo.png")
            val png = logo.inputStream.use { it.readBytes() }
            val resource = checkNotNull(javaClass.getResourceAsStream("/email/cruise-logo.png")).use { it.readBytes() }
            assertThat(png).isEqualTo(resource)
            assertThat(png.copyOfRange(1, 4).decodeToString()).isEqualTo("PNG")
        }
    }

    /** A server that does not offer STARTTLS gets nothing: no sign-in, no message — the connection is dropped. */
    @Test
    fun `a server that does not offer STARTTLS is refused before anything is sent`() {
        val heard =
            withPlainServer { port ->
                assertThatThrownBy { sender.send(message, config("127.0.0.1", port)) }.hasMessageContaining("STARTTLS")
            }

        assertThat(heard).anyMatch { it.startsWith("EHLO") }
        assertThat(heard).noneMatch { it.startsWith("AUTH") || it.startsWith("MAIL FROM") }
    }

    @Test
    fun `TLS from the first byte talks to no server in plain text`() {
        val heard = withPlainServer { port -> assertThatThrownBy { sender.send(message, config("127.0.0.1", port, SmtpSecurity.TLS)) } }

        assertThat(heard).noneMatch { it.startsWith("AUTH") || it.startsWith("MAIL FROM") }
    }

    @Test
    fun `nothing is sent while the server is not set up`() {
        assertThatThrownBy { sender.send(message, config().copy(host = null)) }
            .isInstanceOf(IllegalStateException::class.java)
            .hasMessage("No SMTP host is set — set up Settings → Server → Email")
    }

    /**
     * Runs [client] against an SMTP server on a loopback port that answers in plain text and offers no STARTTLS, and answers
     * every line the server heard from it.
     */
    private fun withPlainServer(client: (Int) -> Unit): List<String> {
        val heard = CopyOnWriteArrayList<String>()
        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { server ->
            val serving =
                Thread {
                    server.accept().use { socket ->
                        socket.soTimeout = 5_000
                        val input = socket.getInputStream().bufferedReader()
                        val output = socket.getOutputStream().bufferedWriter()
                        output.write("220 plain.example ESMTP\r\n")
                        output.flush()
                        runCatching {
                            while (true) {
                                val line = input.readLine() ?: break
                                heard += line
                                output.write(if (line.startsWith("EHLO")) "250-plain.example\r\n250 AUTH PLAIN LOGIN\r\n" else "250 Ok\r\n")
                                output.flush()
                            }
                        }
                    }
                }
            serving.start()
            client(server.localPort)
            serving.join(10_000)
        }
        return heard
    }
}
