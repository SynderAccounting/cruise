package com.synder.cruise.email.controller

import jakarta.mail.AuthenticationFailedException
import jakarta.mail.MessagingException
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.mail.MailSendException

/** What "Send test email" says when the message does not go out: the server's own words, and a hint for refused credentials. */
class EmailTestControllerTest {
    /** Whichever provider the settings name, the hint is the same: the credentials are the settings', and nothing else is. */
    @Test
    fun `refused credentials are told to check the user name and password, naming no provider`() {
        val result = EmailTestController.failure(AuthenticationFailedException("Authentication unsuccessful\n"))

        assertThat(result.ok).isFalse()
        assertThat(result.error).isEqualTo("Authentication unsuccessful")
        assertThat(result.hint).isEqualTo("The SMTP server refused the user name and password: check both on this tab.")
    }

    @Test
    fun `a 535 wrapped by Spring is the same refusal`() {
        val wrapped = MailSendException("Mail server connection failed", MessagingException("535 5.7.8 Username and Password not accepted"))

        val result = EmailTestController.failure(wrapped)

        assertThat(result.error).isEqualTo("Mail server connection failed")
        assertThat(result.hint).isEqualTo(EmailTestController.CREDENTIALS_HINT)
    }

    @Test
    fun `any other failure is its first line, with no hint`() {
        val result = EmailTestController.failure(MessagingException("STARTTLS is required but host does not support STARTTLS\nmore"))

        assertThat(result.error).isEqualTo("STARTTLS is required but host does not support STARTTLS")
        assertThat(result.hint).isNull()
    }
}
