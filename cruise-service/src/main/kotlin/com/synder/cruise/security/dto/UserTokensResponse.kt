package com.synder.cruise.security.dto

/**
 * A person's GitHub tokens, as My profile → GitHub tokens shows them: one per project, never the value. A person's work in
 * a project runs under the token they saved for it, else under the portal's shared token.
 */
data class UserTokensResponse(
    /**
     * Every project the person reaches, projects of ACTIVE organizations first, each with whether they saved a GitHub token
     * for it.
     */
    val projects: List<ProjectTokenResponse> = emptyList(),
)
