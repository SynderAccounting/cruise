package com.synder.cruise.security

import com.synder.cruise.security.domain.Roles
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.authority.SimpleGrantedAuthority
import org.springframework.security.core.context.SecurityContextHolder

/** Runs [block] signed in as the demo account ([Roles.DEMO]) [email], and signs it out afterwards. */
fun <T> asDemoAccount(
    email: String = "demo@example.test",
    block: () -> T,
): T {
    SecurityContextHolder.getContext().authentication =
        UsernamePasswordAuthenticationToken(email, null, listOf(Roles.USER, Roles.DEMO).map { SimpleGrantedAuthority("ROLE_$it") })
    try {
        return block()
    } finally {
        SecurityContextHolder.clearContext()
    }
}
