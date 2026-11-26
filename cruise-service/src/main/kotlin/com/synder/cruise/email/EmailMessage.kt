package com.synder.cruise.email

/**
 * One message as the portal sends it: to one recipient, plain text and HTML ([EmailLayout]), no remote image — the logo
 * goes along inside the message — nothing that tracks. [link] is the one link that carries a token, kept apart so the log of
 * a message that is not sent can show it where that is safe — the dev and test profiles ([EmailDelivery]).
 */
data class EmailMessage(
    val to: String,
    val subject: String,
    val text: String,
    val html: String,
    val link: String? = null,
)
