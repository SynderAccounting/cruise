package com.synder.cruise.security.dto

/** What the sign-in screen and the CLI may know before anybody signs in. */
data class AuthOptionsResponse(
    /** The email domains this portal lets in — lower case, without `@` — or `["*"]` when any account may sign in. */
    val allowedEmailDomains: List<String>,
    /** Who may make a new account now: `CLOSED`, `INVITE_ONLY` or `OPEN`. */
    val signupMode: String,
    /** Whether the sign-up form makes accounts: the mode is not CLOSED. */
    val signUp: Boolean,
    /** The Terms page linked under "Create account"; null while none is set. */
    val termsUrl: String? = null,
    /** The Privacy Policy page linked under "Create account"; null while none is set. */
    val privacyUrl: String? = null,
    /** Whether the portal sends email now: off, the pages that mail a link say so. */
    val emailDelivery: Boolean = false,
    /** The services this portal signs in with now, in the order their buttons show: GOOGLE, GITHUB, ATLASSIAN. */
    val providers: List<String> = emptyList(),
)
