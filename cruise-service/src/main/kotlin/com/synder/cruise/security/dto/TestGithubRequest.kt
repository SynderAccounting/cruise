package com.synder.cruise.security.dto

import java.util.UUID

/**
 * What Test on My profile → GitHub tokens tries: [token] when given, else the one saved for [projectId] — which it names
 * always — on that project's repositories.
 */
data class TestGithubRequest(
    val token: String? = null,
    val projectId: UUID? = null,
)
