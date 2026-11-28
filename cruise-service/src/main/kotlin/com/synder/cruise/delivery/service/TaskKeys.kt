package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.config.DeliverySettingKeys
import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.repository.DeliveryTaskRepository
import com.synder.cruise.settings.service.SettingValidator
import com.synder.cruise.tenancy.TenantContext
import com.synder.cruise.tenancy.repository.ProjectRepository
import java.util.UUID
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Component

/**
 * The keys of tasks made in Cruise: the project's prefix and the project's next number —
 * `BIMP-12`. A task made from a Jira issue keeps the issue's key; these only ever name what Jira does not.
 *
 * The prefix is the project's setting ([DeliverySettingKeys.TASK_KEY_PREFIX]) or, unset, made from the project's own key
 * ([derived]). It may never be the project's Jira key: a key made here would one day be a Jira issue's too, and the Jira
 * sync would meet a task of the same key. The number is the project's counter (`task_key_sequences`), taken with one
 * statement, so two tasks made at the same moment never share one; a key some task holds already — the prefix changed
 * back, say — is passed over. A number taken by a task that then failed to be made is not given again: keys may skip.
 */
@Component
class TaskKeys(
    private val jdbc: JdbcTemplate,
    private val settings: DeliverySettingsResolver,
    private val projects: ProjectRepository,
    private val tasks: DeliveryTaskRepository,
) : SettingValidator {
    /** The next key of a task made in Cruise in the current project. */
    fun next(): String {
        val projectId = TenantContext.get()?.projectId ?: throw IllegalStateException("A task is made in a project: none is open")
        val prefix = prefix(projectId)
        val jiraKey = settings.getString(DeliverySettingKeys.JIRA_PROJECT_KEY, "").trim()
        check(!prefix.equals(jiraKey, ignoreCase = true)) {
            "The task prefix $prefix is the Jira project's key: change it in Project settings → Tasks"
        }
        repeat(MAX_SKIPS) {
            val key = "$prefix-${number(projectId)}"
            if (!tasks.existsByIssueKey(key)) return key
        }
        throw IllegalStateException("No free key for prefix $prefix after $MAX_SKIPS tries: change the prefix in Project settings → Tasks")
    }

    /** The prefix of [projectId]'s tasks made in Cruise: its setting, or one made from its key. */
    fun prefix(projectId: UUID): String {
        val set = settings.getString(DeliverySettingKeys.TASK_KEY_PREFIX, "").trim().uppercase()
        if (set.isNotEmpty()) return set
        val projectKey = projects.findById(projectId).map { it.key }.orElse("task")
        val jiraKey = settings.getString(DeliverySettingKeys.JIRA_PROJECT_KEY, "").trim()
        return derived(projectKey, jiraKey)
    }

    /** The prefix setting checked as it is saved: 2 to 10 Latin letters, stored in capitals. Every other key passes. */
    override fun validate(
        key: String,
        value: String,
    ): String {
        if (key != DeliverySettingKeys.TASK_KEY_PREFIX) return value
        val prefix = value.trim().uppercase()
        if (prefix.isEmpty()) return prefix
        require(PREFIX.matches(prefix)) { "A task prefix is 2 to 10 Latin letters, such as BIMP" }
        val jiraKey = settings.getString(DeliverySettingKeys.JIRA_PROJECT_KEY, "").trim()
        require(!prefix.equals(jiraKey, ignoreCase = true)) { "$prefix is the project's Jira key: tasks made in Cruise need letters of their own" }
        return prefix
    }

    private fun number(projectId: UUID): Int =
        jdbc.queryForObject(
            """
            INSERT INTO task_key_sequences (project_id, last_number) VALUES (?, 1)
            ON CONFLICT (project_id) DO UPDATE SET last_number = task_key_sequences.last_number + 1, updated_at = now()
            RETURNING last_number
            """.trimIndent(),
            Int::class.java,
            projectId,
        )!!

    companion object {
        private val PREFIX = Regex("^[A-Z]{2,10}$")

        /** The longest prefix, as the setting allows: with `-` and a number it fits `issue_key varchar(20)`. */
        private const val MAX_PREFIX = 10

        /** How many keys some task already holds [next] passes over before it gives up. */
        private const val MAX_SKIPS = 50

        /**
         * A prefix made from a project's key: the initials of its words when it has several (`qa-automation` → `QA`,
         * `b-importer` → `BI`; ten at most), else its first four letters (`backend` → `BACK`); never [jiraKey] — a `C` is added then.
         */
        fun derived(
            projectKey: String,
            jiraKey: String = "",
        ): String {
            val words = projectKey.split('-', '_', ' ').map { word -> word.filter { it.isLetter() && it.code < 128 } }.filter { it.isNotEmpty() }
            val letters = words.joinToString("")
            var prefix =
                when {
                    words.size > 1 -> words.joinToString("") { it.take(1) }.take(MAX_PREFIX)
                    else -> letters.take(4)
                }.uppercase()
            if (prefix.length < 2) prefix = "TASK"
            if (prefix.equals(jiraKey, ignoreCase = true)) prefix = if (prefix.length < MAX_PREFIX) "${prefix}C" else prefix.dropLast(1) + "C"
            return prefix
        }
    }
}
