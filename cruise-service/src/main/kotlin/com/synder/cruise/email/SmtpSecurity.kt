package com.synder.cruise.email

/** How the SMTP connection is secured — never in plain text. */
enum class SmtpSecurity {
    /** A plain connection the server must upgrade with STARTTLS before anything is sent; refused when it does not offer it. */
    STARTTLS,

    /** TLS from the first byte. */
    TLS,
    ;

    companion object {
        /** [value] as a security, in any case and with spaces around it; null for anything else. */
        fun parse(value: String?): SmtpSecurity? = value?.trim()?.uppercase()?.let { name -> entries.firstOrNull { it.name == name } }
    }
}
