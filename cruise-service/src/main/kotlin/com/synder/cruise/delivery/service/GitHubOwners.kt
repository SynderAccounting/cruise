package com.synder.cruise.delivery.service

/** A task's GitHub [owner] ([TaskGitHubIdentityService.ownerOf]) and [tokenOwner], whose token its work uses (null: the bot's). */
data class GitHubOwners(
    val owner: String?,
    val tokenOwner: String?,
)
