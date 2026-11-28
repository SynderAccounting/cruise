package com.synder.cruise.integration.github

/**
 * A GitHub account, as the API reports it for a token.
 *
 * [email] is null when the account keeps it private, which is the common case — hence [commitEmail], the
 * no-reply address GitHub always resolves back to the account.
 */
data class GitHubAccount(
    val login: String,
    val id: Long?,
    val name: String?,
    val email: String?,
) {
    /** The address to author a commit with, so GitHub attributes it to this account. */
    val commitEmail: String
        get() = email ?: if (id != null) "$id+$login@users.noreply.github.com" else "$login@users.noreply.github.com"

    /** What to show as the commit author's name. */
    val commitName: String
        get() = name ?: login
}
