package com.synder.cruise.security.domain

import org.springframework.http.server.PathContainer
import org.springframework.web.util.pattern.PathPattern
import org.springframework.web.util.pattern.PathPatternParser

/**
 * What a demo account ([Roles.DEMO]) may not change, whatever else it holds: the areas below take its reads and refuse its
 * writes — a project's settings, prompts and agents and the repository actions beside them, its own profile, GitHub tokens
 * and ways to sign in, organizations and projects (leaving one, making one, joining one by an invitation), and the platform
 * admin panel. Everything else follows its roles as for anyone: a demo account holding Product Owner acts on tasks as one, a
 * demo account with no project role only looks, and it opens projects, signs in and out as anybody does.
 */
object DemoAccount {
    /** What a refused request answers, and what the pages say beside the controls a demo account cannot use. */
    const val REFUSAL = "This is a demo account: it shows settings, its profile and its organization as they are, and changes none of them."

    /**
     * The areas whose writes a demo account is refused, each with everything below it. They match as Spring MVC matches a
     * handler, on the decoded segments of the path, so an encoded letter or a segment's parameters spell the same area.
     */
    private val LOCKED: List<PathPattern> =
        listOf(
            "/api/settings",
            "/api/prompts",
            "/api/delivery/agents",
            "/api/delivery/repos",
            "/api/delivery/running-tasks",
            "/api/users/me/profile",
            "/api/users/me/tokens",
            "/api/auth/sign-in-methods",
            "/api/org",
            "/api/project",
            "/api/organizations",
            "/api/invitations/accept",
            "/api/invitations/decline",
            "/api/admin",
        ).map { area -> PathPatternParser.defaultInstance.parse("$area/**") }

    /** Writes inside a locked area that change nothing: a prompt rendered for a task, to read it whole. */
    private val READS_BY_POST: List<PathPattern> = listOf(PathPatternParser.defaultInstance.parse("/api/prompts/{name}/preview"))

    private val READ_METHODS = setOf("GET", "HEAD", "OPTIONS")

    /** Whether a demo account's [method] request to [path] (the path inside the application as sent, no query) is refused. */
    fun refuses(
        method: String,
        path: String,
    ): Boolean {
        if (method.uppercase() in READ_METHODS) return false
        val segments = PathContainer.parsePath(path)
        if (READS_BY_POST.any { it.matches(segments) }) return false
        return LOCKED.any { it.matches(segments) }
    }
}
