package com.synder.cruise.tenancy

import mu.KotlinLogging
import org.hibernate.resource.jdbc.spi.StatementInspector

private val logger = KotlinLogging.logger {}

/**
 * The list of what is left to wrap: a statement on a project's table issued with no tenant set is reported once per table
 * and calling chain ([OncePerCaller]), with what became of it — the portal "ran it as no project: reads see nothing,
 * inserts fail". Every line in the log is a path to give a tenant. The statement itself is passed on unchanged.
 * A tenant set only after the session opened is [TenantSessionGuard]'s to report: this inspector sees a tenant set and
 * stays quiet. So it does for work that runs as nobody ([TenantContext.runAsNobody]): no tenant there is a choice, not a
 * path to wrap.
 */
class MissingTenantInspector(
    warn: (String) -> Unit = { message -> logger.warn { message } },
) : StatementInspector {
    private val reports = OncePerCaller(warn)

    override fun inspect(sql: String): String {
        if (TenantContext.get() == null && !TenantContext.isNobody()) {
            PROJECT_TABLE.find(sql)?.value?.let { table ->
                reports.report(table) { chain -> "No tenant set for a statement on $table, from $chain — the portal $OUTCOME" }
            }
        }
        return sql
    }

    companion object {
        /** What became of a statement issued with no tenant set. */
        private const val OUTCOME = "ran it as no project: reads see nothing, inserts fail"

        /**
         * Every table of a project's data — the 22 that carry project_id, session_prompts,
         * task_bugs, task_links and task_link_rejections, task_settings,
         * task_prompts, task_slack_channels, slack_questions. ProjectTablesIntegrationTest holds it equal to the tables of the entities under a
         * project and to the schema's project_id columns.
         */
        internal val TABLES =
            listOf(
                "delivery_tasks",
                "delivery_repos",
                "delivery_agents",
                "chats",
                "chat_messages",
                "delivery_repo_targets",
                "delivery_phase_timings",
                "delivery_feedback",
                "delivery_insights",
                "delivery_qa_clarifications",
                "delivery_task_log_archive",
                "jira_handovers",
                "source_snapshots",
                "source_items",
                "task_snapshot_reading",
                "research_conflicts",
                "needs_human_flags",
                "pr_file_baselines",
                "delivery_bug_fixes",
                "delivery_bug_fix_prs",
                "delivery_bug_fix_feedback",
                "phase_executions",
                "session_prompts",
                "task_bugs",
                "task_links",
                "task_link_rejections",
                "task_settings",
                "task_prompts",
                "task_slack_channels",
                "slack_questions",
            )

        /** Any of [TABLES] as a whole word: one scan of the statement finds the first project table it names. */
        private val PROJECT_TABLE = Regex(TABLES.joinToString("|", prefix = "\\b(?:", postfix = ")\\b"))
    }
}
