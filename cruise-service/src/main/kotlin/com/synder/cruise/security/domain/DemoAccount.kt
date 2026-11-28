package com.synder.cruise.security.domain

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

    /** The areas, by path prefix, whose writes a demo account is refused. */
    private val LOCKED =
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
        )

    /** Writes inside a locked area that change nothing: a prompt rendered for a task, to read it whole. */
    private val READS_BY_POST = listOf(Regex("^/api/prompts/[^/]+/preview$"))

    private val READ_METHODS = setOf("GET", "HEAD", "OPTIONS")

    /** Whether a demo account's [method] request to [path] (the path inside the application, no query) is refused. */
    fun refuses(
        method: String,
        path: String,
    ): Boolean {
        if (method.uppercase() in READ_METHODS) return false
        if (READS_BY_POST.any { it.matches(path) }) return false
        return LOCKED.any { area -> path == area || path.startsWith("$area/") }
    }
}
