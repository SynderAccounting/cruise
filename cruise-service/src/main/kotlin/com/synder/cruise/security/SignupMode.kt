package com.synder.cruise.security

/** Who may make a new account. [AllowedEmailDomains] stays the outer filter of every way in. */
enum class SignupMode {
    /**
     * No new account but a company domain's person's, by Google, or an open invitation's address — the door with invitations.
     */
    CLOSED,

    /** Anyone [AllowedEmailDomains] admits makes an account, and waits for an invitation. */
    INVITE_ONLY,

    /** Anyone admitted makes an account, and an organization of their own. */
    OPEN,
    ;

    companion object {
        /** [value] as a mode, in any case and with spaces around it; null for anything else. */
        fun parse(value: String?): SignupMode? = value?.trim()?.uppercase()?.let { name -> entries.firstOrNull { it.name == name } }
    }
}
