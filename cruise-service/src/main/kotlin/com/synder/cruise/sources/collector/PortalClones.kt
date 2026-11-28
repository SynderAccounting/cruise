package com.synder.cruise.sources.collector

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.config.GitHubOrgName
import com.synder.cruise.sources.SourceSettings
import java.io.File
import org.springframework.stereotype.Component

/**
 * The open project's repositories as an agent's sources see them: whether the portal keeps a clone of one —
 * what `GET …/repos/{repo}/archive` is made from — and where the agent clones it itself when it does not. An organization
 * whose sessions don't run on Cruise's servers has no clone: its repositories are never initialized here, and its agents
 * clone the code they work on.
 */
@Component
class PortalClones(
    private val settings: DeliverySettingsResolver,
    private val sources: SourceSettings,
) {
    /** The portal's clone of [repo] under the open project's repositories' base, or null when it keeps none. */
    fun of(repo: String): File? =
        File(settings.getString(DeliverySettingKeys.REPOS_BASE_PATH, "/opt/repos"), repo).takeIf { File(it, ".git").exists() }

    /**
     * Where an agent clones [repo] from — the address its work order names (`agentCloneUrl` of the git source); null while
     * the GitHub organization is not set, or the git source cannot be read: the index still answers without it.
     */
    fun agentCloneUrlOf(repo: String): String? =
        GitHubOrgName.of(settings)?.let { org -> runCatching { sources.git().agentCloneUrlOf(org, repo) }.getOrNull() }
}
