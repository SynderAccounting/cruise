package com.synder.cruise.security.dto

/** One organization of the person's, as `/api/auth/me` lists them: whether they run it, and the projects they reach in it. */
data class MembershipSummary(
    val id: String,
    /** The name its addresses carry, and an `X-Cruise-Org` header may name it by. */
    val slug: String,
    val name: String,
    val status: String,
    /** Whether the person runs it. */
    val manager: Boolean,
    /** The projects they can open in it, with their roles in each. */
    val projects: List<ProjectSummary>,
    /**
     * The project of this organization they opened last, which the switcher opens when they pick it; null when none is
     * remembered, or the one remembered is out of their reach by now (archived, or taken from them).
     */
    val lastProjectId: String? = null,
)
