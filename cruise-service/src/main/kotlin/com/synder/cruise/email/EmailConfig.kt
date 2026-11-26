package com.synder.cruise.email

/**
 * The platform's email settings as they are at one moment. Nothing here has a value of the code's own: a row
 * that is missing, empty or unreadable is not set, and mail goes out only once the server, its port and security and the
 * sender are all set ([missing]) and the switch is on ([delivering]). As text — in a log line, an exception's message, a
 * debugger — the user name and the password are masked ([masked]), as a revealed setting's value is.
 */
data class EmailConfig(
    val enabled: Boolean,
    val host: String?,
    val port: Int?,
    val security: SmtpSecurity?,
    val username: String? = null,
    val password: String? = null,
    val fromAddress: String?,
    val fromName: String?,
    val replyTo: String?,
) {
    /** What keeps a message from going out at all, as a person reads it; null when nothing does. */
    fun missing(): String? =
        when {
            host == null -> "No SMTP host is set"
            port == null -> "No SMTP port is set"
            security == null -> "The SMTP security is neither STARTTLS nor TLS"
            fromAddress == null -> "No sender address is set"
            else -> null
        }

    /** Whether messages are sent now: switched on, and set up. */
    val delivering: Boolean get() = enabled && missing() == null

    override fun toString(): String =
        "EmailConfig(enabled=$enabled, host=$host, port=$port, security=$security, username=${masked(username)}, " +
            "password=${masked(password)}, fromAddress=$fromAddress, fromName=$fromName, replyTo=$replyTo)"
}
