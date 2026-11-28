package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.config.GitHubOrgName
import com.synder.cruise.integration.github.GitHubClient
import java.io.File
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.`when`

/**
 * A teardown's GitHub steps are best-effort, their failures warnings — a GitHub organization that is not set included
 * — its callers (a repository leaving a task, a full rework, a delete) must still finish their own writes.
 */
class RepoTargetTeardownServiceTest {
    @TempDir lateinit var repos: File

    private val gitHub = mock(GitHubClient::class.java)
    private val workspaces = mock(SessionWorkspaceManager::class.java)
    private val settings = mock(DeliverySettingsResolver::class.java)

    private fun teardown(org: String): RepoTargetTeardownService {
        `when`(settings.getString(DeliverySettingKeys.GITHUB_ORG, "")).thenReturn(org)
        `when`(settings.getString(DeliverySettingKeys.REPOS_BASE_PATH, "/opt/repos")).thenReturn(repos.path)
        `when`(settings.getString(DeliverySettingKeys.BASE_BRANCH, "")).thenReturn("main")
        return RepoTargetTeardownService(gitHub, workspaces, GitExecutor(), settings)
    }

    @Test
    fun `with no GitHub organization the GitHub steps are a warning, and the local teardown still runs`() {
        val warnings = teardown("").teardown("core", "ACME-1-AI", "https://github.com/acme/core/pull/7", deleteRemoteBranch = true)

        assertThat(warnings).containsExactly("Left on GitHub in core: ${GitHubOrgName.NOT_SET}")
        verifyNoInteractions(gitHub)
        verify(workspaces).release("core", "ACME-1-AI")
        assertThat(teardown("").teardownRemote("core", "ACME-1-AI", null)).containsExactly("Left on GitHub in core: ${GitHubOrgName.NOT_SET}")
    }

    @Test
    fun `with nothing to do on GitHub the GitHub organization is not even asked`() {
        val warnings = teardown("").teardown("core", "ACME-1-AI", prUrl = null, deleteRemoteBranch = false)

        assertThat(warnings).isEmpty()
        verifyNoInteractions(gitHub)
    }

    @Test
    fun `with the GitHub organization set the pull request is closed and the branch deleted in it`() {
        val warnings = teardown("acme").teardown("core", "ACME-1-AI", "https://github.com/acme/core/pull/7", deleteRemoteBranch = true)

        assertThat(warnings).isEmpty()
        verify(gitHub).closePr("acme", "core", 7)
        verify(gitHub).deleteBranch("acme", "core", "ACME-1-AI")
    }
}
