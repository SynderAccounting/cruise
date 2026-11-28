package com.synder.cruise.security.domain

/** How the account came to be: by a password form or a manager (LOCAL), or by a sign-in with a service. */
enum class AuthProvider {
    LOCAL,
    GOOGLE,
    GITHUB,
    ATLASSIAN,
}
