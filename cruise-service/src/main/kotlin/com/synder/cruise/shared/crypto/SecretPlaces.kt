package com.synder.cruise.shared.crypto

import java.util.UUID

/** Where a stored secret lives, as an error about it names the place: never the value. */
object SecretPlaces {
    /** A settings row: its key, and the organization and project it belongs to — neither for a platform row. */
    fun setting(
        key: String,
        orgId: UUID?,
        projectId: UUID?,
    ): String =
        when {
            orgId == null -> "the setting $key (platform)"
            projectId == null -> "the setting $key (organization $orgId)"
            else -> "the setting $key (organization $orgId, project $projectId)"
        }

    /** A user's GitHub token for one project (`user_project_tokens`): the user and the project. */
    fun userProjectToken(
        userId: UUID?,
        projectId: UUID?,
    ): String = "the GitHub token of user $userId for project $projectId"
}
