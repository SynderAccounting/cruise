package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.config.BugStep
import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.config.JiraStep
import org.mockito.Mockito.lenient

/**
 * The Jira workflow a test's project names. The code assumes no status, label or rule of its own, so a test that expects
 * a move says what the project named: [named] makes a mocked resolver answer with these statuses, and a test that wants
 * another workflow, or none for a step, passes its own.
 */
object TestWorkflow {
    val TASK_STATUSES: Map<JiraStep, String> =
        mapOf(
            JiraStep.WORK_START to "In Progress",
            JiraStep.IMPLEMENT_DONE to "Ready for Review",
            JiraStep.REVIEW_ACTIVITY to "In Review",
            JiraStep.REVIEW_READY to "QUEUED FOR TEST",
            JiraStep.QA_STARTED to "In Testing",
            JiraStep.REWORK to "Rework",
            JiraStep.DONE to "MERGE TO PROD",
        )

    val BUG_STATUSES: Map<BugStep, String> =
        mapOf(
            BugStep.FIX_START to "In Progress",
            BugStep.FIX_PR_OPEN to "Ready for Review",
            BugStep.REVIEW_ACTIVITY to "In Review",
            BugStep.FIX_MERGED to "QUEUED FOR TEST",
            BugStep.REWORK to "Rework",
        )

    /** Rules a project may write to drop two reviewers' templated verdicts (`delivery.review-comment-noise-rules`). */
    val NOISE_RULES: List<String> =
        listOf(
            "review-bot-two: Final recommendation + **APPROVE**",
            "review-bot-one: Approve with Comments",
        )

    /** [statuses] as `delivery.jira-status-map` holds them: step key → status. */
    fun asStored(statuses: Map<JiraStep, String> = TASK_STATUSES): Map<String, String> = statuses.mapKeys { it.key.key }

    /** Makes the mocked [settings] answer as a project that named [task] and [bug]; a step left out has no status. */
    fun named(
        settings: DeliverySettingsResolver,
        task: Map<JiraStep, String> = TASK_STATUSES,
        bug: Map<BugStep, String> = BUG_STATUSES,
    ) {
        JiraStep.entries.forEach { step -> lenient().`when`(settings.jiraStatus(step)).thenReturn(task[step]) }
        BugStep.entries.forEach { step -> lenient().`when`(settings.bugStatus(step)).thenReturn(bug[step]) }
        lenient().`when`(settings.getStringMap(DeliverySettingKeys.JIRA_STATUS_MAP, emptyMap())).thenReturn(asStored(task))
    }

    /** Makes the mocked [settings] answer with [NOISE_RULES]. */
    fun noiseRules(settings: DeliverySettingsResolver) {
        lenient().`when`(settings.getList(DeliverySettingKeys.REVIEW_COMMENT_NOISE_RULES, emptyList())).thenReturn(NOISE_RULES)
    }
}
