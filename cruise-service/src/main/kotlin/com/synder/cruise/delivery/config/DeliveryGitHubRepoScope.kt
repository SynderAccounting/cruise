package com.synder.cruise.delivery.config

import com.synder.cruise.integration.github.GitHubRepoScope
import org.springframework.stereotype.Component

/**
 * The delivery module's answer to "which repositories does the portal work in?" — the same settings every
 * phase, clone and pull request already uses, so a token test cannot pass against a different list than the
 * work runs against.
 */
@Component
class DeliveryGitHubRepoScope(
    private val settings: DeliverySettingsResolver,
) : GitHubRepoScope {
    override fun org(): String = GitHubOrgName.require(settings)

    override fun targetRepos(): List<String> = RepoNames.configured(settings)
}
