package com.synder.cruise.security

import com.synder.cruise.security.domain.Roles
import org.springframework.security.core.context.SecurityContextHolder

/**
 * Who is on the other end of the current request — the authenticated principal's email and the roles it
 * carries, read from the thread's security context.
 *
 * Spring's own `hasRole` covers "may this endpoint be called at all". This covers the rest: rules that
 * depend on WHICH row is being touched (your own agent versus somebody else's) or on what a role is
 * allowed to ask for (which phases you may register an agent to serve). Those cannot live in an
 * annotation, so they live in the service — and this is what the service asks.
 *
 * Returns nothing rather than throwing when there is no authentication: a scheduler thread has no
 * caller, and code reached from both a request and a job must be able to tell the difference.
 */
object Caller {
    /** The principal's name, which for a person is their email; null on an unauthenticated thread. */
    fun email(): String? = SecurityContextHolder.getContext().authentication?.name

    fun isAdmin(): Boolean = hasRole(Roles.ADMIN)

    /** Runs the current organization: the request's tenant holds the person's MANAGER membership. */
    fun isManager(): Boolean = hasRole(Roles.MANAGER)

    /** A shared demo account: it looks and changes nothing but what its project roles allow on tasks ([Roles.DEMO]). */
    fun isDemo(): Boolean = hasRole(Roles.DEMO)

    /**
     * Refuses a demo account ([DemoAccountRefusal]) at a service that changes what it may only look at: the second line behind
     * the request check, whatever path reached the service.
     */
    fun refuseDemo() {
        if (isDemo()) throw DemoAccountRefusal()
    }

    fun hasRole(role: String): Boolean =
        SecurityContextHolder
            .getContext()
            .authentication
            ?.authorities
            ?.any { it.authority == "ROLE_$role" } == true

    /** True when [email] is this caller — case-insensitively, since an email's case is not its identity. */
    fun isSelf(email: String?): Boolean {
        val me = email() ?: return false
        return email?.trim()?.equals(me.trim(), ignoreCase = true) == true
    }
}
