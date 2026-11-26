package com.synder.cruise.integration.github

/** A repository a token could not read, and the status GitHub answered for it. */
data class RepoAccess(
    val repo: String,
    val status: Int,
)
