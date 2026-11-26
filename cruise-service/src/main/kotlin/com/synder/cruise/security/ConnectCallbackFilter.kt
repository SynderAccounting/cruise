package com.synder.cruise.security

import com.synder.cruise.tenancy.repository.OrganizationRepository
import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import java.util.UUID
import org.springframework.web.filter.OncePerRequestFilter
import org.springframework.web.util.UriComponentsBuilder

/**
 * A service's return from an organization's connection that shares the sign-in's callback with it ([callbackPath]): a
 * request whose `state` is the connection's ([statePrefix]) is taken here, before the sign-in's filter would refuse a state
 * it never issued, and the browser is sent on to the settings page of the organization that started it
 * (`/o/{slug}/settings`, [tab]) with the state and the code — `<parameter>-state`, `<parameter>-code` — or the service's
 * error (`<parameter>-error`). The page completes the connection as its signed-in manager; nothing is exchanged or written
 * here. Any other request passes on untouched.
 *
 * The organization is the one the connection's state was issued for ([organizationSlug]); when it cannot be read — the
 * state expired or unknown, or its organization gone — the browser goes to the old address, `/org/settings`, which the UI
 * redirects to the organization it is in.
 */
abstract class ConnectCallbackFilter(
    frontendUrl: String,
    private val callbackPath: String,
    private val statePrefix: String,
    private val tab: String,
    private val parameter: String,
    private val service: String,
    /** The slug of the organization a connection's `state` was started for; null when it cannot be told. */
    private val organizationSlug: (String) -> String?,
) : OncePerRequestFilter() {
    private val base = frontendUrl.trim().trimEnd('/')

    override fun shouldNotFilter(request: HttpServletRequest): Boolean =
        request.method != "GET" ||
            request.requestURI != callbackPath ||
            request.getParameter("state")?.startsWith(statePrefix) != true

    override fun doFilterInternal(
        request: HttpServletRequest,
        response: HttpServletResponse,
        filterChain: FilterChain,
    ) {
        val state = request.getParameter("state")
        val code = request.getParameter("code")?.takeIf { it.isNotBlank() }
        val error = request.getParameter("error_description") ?: request.getParameter("error") ?: "$service sent no code"
        val query =
            listOf("tab" to tab, "$parameter-state" to state) +
                if (code != null) "$parameter-code" to code else "$parameter-error" to error.take(MAX_ERROR)
        // Each value as a variable, which is encoded whole: a `+` or `/` of a code reaches the page as itself.
        val page = UriComponentsBuilder.fromUriString(base + settingsPage(state))
        query.forEachIndexed { i, (name, _) -> page.queryParam(name, "{$i}") }
        response.sendRedirect(page.encode().buildAndExpand(*query.map { it.second }.toTypedArray()).toUriString())
    }

    /** The settings page of the organization [state] was started for, else the old address the UI redirects. */
    private fun settingsPage(state: String): String {
        val slug =
            try {
                organizationSlug(state)
            } catch (e: Exception) {
                logger.warn("The organization of a $service connection could not be read, so its return goes to $LEGACY_SETTINGS_PAGE: ${e.message}")
                null
            }
        return slug?.let { "/o/$it/settings" } ?: LEGACY_SETTINGS_PAGE
    }

    companion object {
        /** Organization settings at the old address, which the UI sends to the current organization's (`/org/:page`). */
        const val LEGACY_SETTINGS_PAGE = "/org/settings"

        /** How much of the service's error the page is handed. */
        private const val MAX_ERROR = 300

        /** The slug of organization [orgId], read when [orgId] is known; null otherwise or when it is gone. */
        fun slugOf(
            organizations: OrganizationRepository,
            orgId: UUID?,
        ): String? = orgId?.let { organizations.findById(it).orElse(null)?.slug }
    }
}
