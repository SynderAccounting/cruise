package com.synder.cruise.delivery.service

import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.domain.reposCsvToNames

/**
 * Validates a requested repo scope against [task] and normalises it to the CSV stored in
 * `delivery_tasks.rework_repos`, or null for "every repository".
 *
 * Null/empty means the operator narrowed nothing, and the COMPLETE set normalises to null too — "all
 * selected" must not leave per-run state behind for the next run to trip over. A name that is not one of the
 * task's repositories is a bad request, not a silent no-op: it throws, and the shared controller advice turns
 * that into a 400.
 *
 * [primaryRepo] fixes the canonical order (primary first, then alphabetical), the same order the UI shows and
 * the sessions run in.
 */
internal fun resolveReworkScope(
    task: DeliveryTask,
    repos: List<String>?,
    primaryRepo: String,
): String? {
    val wanted =
        repos
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            ?.distinct()
            .orEmpty()
    if (wanted.isEmpty()) return null
    val all = task.targetsSorted(primaryRepo).map { it.repo }
    val unknown = wanted.filterNot { it in all }
    require(unknown.isEmpty()) {
        "Unknown repositor${if (unknown.size == 1) "y" else "ies"} for ${task.issueKey}: ${unknown.joinToString(", ")}"
    }
    if (wanted.size == all.size) return null
    return all.filter { it in wanted }.joinToString(",")
}

/** " (repo-a, repo-b)" for a scoped run, "" without one — so an unscoped log marker stays byte-identical. */
internal fun reworkScopeSuffix(scope: String?): String = reposCsvToNames(scope)?.let { " (${it.joinToString(", ")})" } ?: ""

/**
 * What the audit log should say about a rework. The audit aspect only sees the response body, which for these
 * endpoints is a task dump or a warnings list — so the acting code states the scope itself.
 */
internal fun reworkAuditSummary(
    action: String,
    task: DeliveryTask,
    scope: String?,
): String {
    val where = reposCsvToNames(scope)?.let { "${it.joinToString(", ")} only" } ?: "all repositories"
    return "$action ${task.issueKey}: $where"
}
