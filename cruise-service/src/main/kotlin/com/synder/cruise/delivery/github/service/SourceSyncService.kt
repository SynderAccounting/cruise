package com.synder.cruise.delivery.github.service

import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.dto.SourcesSyncResult
import com.synder.cruise.delivery.github.GitHubIntakeSettings
import com.synder.cruise.delivery.github.IntakeLock
import com.synder.cruise.delivery.service.DeliveryJiraSyncService
import org.springframework.stereotype.Service

/**
 * Sync sources: a person's run of every intake the project uses, at once — Jira when it names a Jira project, its
 * GitHub issues when it takes them — under the project's [IntakeLock], so it never runs beside the scheduled one. An intake
 * that fails says why and does not stop the other.
 */
@Service
class SourceSyncService(
    private val deliveryJiraSyncService: DeliveryJiraSyncService,
    private val gitHubIssueIntakeService: GitHubIssueIntakeService,
    private val gitHubSettings: GitHubIntakeSettings,
    private val settings: DeliverySettingsResolver,
    private val intakeLock: IntakeLock,
) {
    /**
     * Why Sync sources has nothing to run in the open project — no Jira project named, no GitHub issues taken — or null when
     * an intake is in use. The button is inert with it, and a run asked for anyway answers it.
     */
    fun nothingToSync(): String? = if (jiraProject() || gitHubSettings.enabled()) null else NOTHING_TO_SYNC

    fun syncAll(): SourcesSyncResult {
        nothingToSync()?.let { return SourcesSyncResult(nothingToSync = it) }
        return intakeLock.forProject {
            val jira = if (jiraProject()) runCatching { deliveryJiraSyncService.syncFromJira() } else null
            val github = if (gitHubSettings.enabled()) runCatching { gitHubIssueIntakeService.sync() } else null
            SourcesSyncResult(
                jira = jira?.getOrNull(),
                jiraError = jira?.exceptionOrNull()?.let { it.message ?: it.javaClass.simpleName },
                github = github?.getOrNull(),
                githubError = github?.exceptionOrNull()?.let { it.message ?: it.javaClass.simpleName },
            )
        }
    }

    private fun jiraProject(): Boolean = runCatching { settings.jiraProjectKey() }.isSuccess

    companion object {
        const val NOTHING_TO_SYNC =
            "Nothing to sync: this project takes its tasks from no source yet. Its Jira project key is not set, and Take " +
                "tasks from GitHub issues is off — both in the project's Settings."
    }
}
