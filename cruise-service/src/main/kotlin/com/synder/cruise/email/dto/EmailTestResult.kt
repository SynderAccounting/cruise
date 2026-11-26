package com.synder.cruise.email.dto

/** What "Send test email" found: the server's last reply when the message went out, else why it did not, with a hint. */
data class EmailTestResult(
    val ok: Boolean,
    /** The SMTP server's last reply, such as "250 Ok 0101…"; null when the message did not go out. */
    val response: String? = null,
    /** Why the message did not go out, as the server or the settings say it; null when it went out. */
    val error: String? = null,
    /** What to check, when the server refused the user name and password; null otherwise. */
    val hint: String? = null,
)
