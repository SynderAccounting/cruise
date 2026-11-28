package com.synder.cruise.delivery.service

import com.synder.cruise.integration.github.GitHubMember

/** What the reviewer pickers are given: who is in the org, whether GitHub could be read, and who the bot is. */
data class GitHubMemberList(
    val members: List<GitHubMember>,
    /** True when GitHub could not be read — an empty list then means "unknown", not "nobody". */
    val failed: Boolean = false,
    /**
     * The portal's own account. GitHub rejects the whole review request when it names the pull request's
     * author, so [ReviewHandoffService] strips this login before asking; the picker marks it instead of
     * letting an operator configure something that does nothing.
     */
    val botLogin: String? = null,
    /**
     * Why the list cannot be trusted, in words the settings screen shows verbatim; null when it is fine.
     *
     * Separate from [failed] because the two are not the same event: GitHub answers a requester who may not
     * see an organization's members with 200 and an empty array, so "nothing came back" is a problem worth
     * naming even though nothing went wrong at the HTTP level.
     */
    val problem: String? = null,
)
