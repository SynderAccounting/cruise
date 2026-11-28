package com.synder.cruise.email

/** What carries a message to its recipient: SMTP ([SmtpEmailSender]); in tests, a capture that keeps it. */
fun interface EmailSender {
    /** Sends [message] through the server [config] names, on this thread; answers the server's last reply. Throws when it is not sent. */
    fun send(
        message: EmailMessage,
        config: EmailConfig,
    ): String
}
