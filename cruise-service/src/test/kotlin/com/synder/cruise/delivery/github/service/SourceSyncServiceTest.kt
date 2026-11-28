package com.synder.cruise.delivery.github.service

import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.github.GitHubIntakeSettings
import com.synder.cruise.delivery.github.IntakeLock
import com.synder.cruise.delivery.service.DeliveryJiraSyncService
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.Mockito
import org.mockito.Mockito.never
import org.mockito.Mockito.verify

/** Sync sources with no source to sync from: it says so, before running anything, and the button reads the same words. */
class SourceSyncServiceTest {
    private val jiraSync = Mockito.mock(DeliveryJiraSyncService::class.java)
    private val githubIntake = Mockito.mock(GitHubIssueIntakeService::class.java)
    private val githubSettings = Mockito.mock(GitHubIntakeSettings::class.java)
    private val settings = Mockito.mock(DeliverySettingsResolver::class.java)
    private val service = SourceSyncService(jiraSync, githubIntake, githubSettings, settings, IntakeLock())

    private fun sources(
        jiraProject: Boolean,
        githubIssues: Boolean,
    ) {
        if (jiraProject) {
            Mockito.`when`(settings.jiraProjectKey()).thenReturn("ACME")
        } else {
            Mockito.`when`(settings.jiraProjectKey()).thenThrow(IllegalStateException("delivery.jira-project-key is not set"))
        }
        Mockito.`when`(githubSettings.enabled()).thenReturn(githubIssues)
    }

    @Test
    fun `with no Jira project and GitHub issues off there is nothing to sync - it says why, and nothing runs`() {
        sources(jiraProject = false, githubIssues = false)

        val result = service.syncAll()

        assertThat(service.nothingToSync()).isEqualTo(SourceSyncService.NOTHING_TO_SYNC)
        assertThat(result.nothingToSync).isEqualTo(SourceSyncService.NOTHING_TO_SYNC)
        assertThat(listOf(result.jira, result.jiraError, result.github, result.githubError)).containsOnlyNulls()
        verify(jiraSync, never()).syncFromJira()
        verify(githubIntake, never()).sync()
    }

    @Test
    fun `a Jira project or GitHub issues alone is something to sync`() {
        sources(jiraProject = true, githubIssues = false)
        assertThat(service.nothingToSync()).isNull()

        Mockito.reset(settings)
        sources(jiraProject = false, githubIssues = true)
        assertThat(service.nothingToSync()).isNull()
    }
}
