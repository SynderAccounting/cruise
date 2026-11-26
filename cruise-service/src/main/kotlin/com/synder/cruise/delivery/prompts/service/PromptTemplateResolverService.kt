package com.synder.cruise.delivery.prompts.service

import com.synder.cruise.delivery.domain.DeliveryTask
import com.synder.cruise.delivery.prompts.PromptKey
import com.synder.cruise.delivery.prompts.PromptSource
import com.synder.cruise.delivery.prompts.PromptTemplate
import com.synder.cruise.delivery.prompts.PromptTemplateCatalog
import com.synder.cruise.delivery.prompts.PromptTemplateRenderer
import com.synder.cruise.delivery.prompts.PromptTemplates
import com.synder.cruise.delivery.prompts.TemplateUse
import com.synder.cruise.delivery.prompts.domain.PromptTemplateRow
import com.synder.cruise.delivery.prompts.repository.PromptTemplateRowRepository
import com.synder.cruise.delivery.prompts.repository.TaskPromptRowRepository
import com.synder.cruise.delivery.snapshot.KeptSettings
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.repository.ProjectRepository
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import mu.KotlinLogging
import org.springframework.stereotype.Service

private val logger = KotlinLogging.logger {}

/**
 * Which template of each key a project's sessions read: the project's own, else its organization's, else the code's. A
 * stored template that no longer passes [PromptTemplateRenderer.problems] — a later release made a placeholder REQUIRED that
 * it lacks — is passed over for the level above, so a session never starts from a text the portal cannot use (fail-open);
 * the server's log says so once per template version, and the run records the source it actually got.
 */
@Service
class PromptTemplateResolverService(
    private val rows: PromptTemplateRowRepository,
    private val projects: ProjectRepository,
    /** What each task keeps of its settings; null only in tests that build this by hand — every task reads its project's. */
    private val kept: KeptSettings? = null,
    /** The texts written for one task; null only in tests that build this by hand — no task has one. */
    private val taskTexts: TaskPromptRowRepository? = null,
) : PromptTemplateSource {
    private val reported: MutableSet<String> = ConcurrentHashMap.newKeySet()

    override fun forProject(projectId: UUID?): PromptTemplates {
        if (projectId == null) return PromptTemplates.BUILT_IN
        val orgId = projects.findById(projectId).orElse(null)?.orgId ?: return PromptTemplates.BUILT_IN
        return resolve(orgId, projectId)
    }

    /**
     * Each key's template as [task]'s current snapshot version keeps it: a project's or the organization's at the version it
     * recorded — versions are never changed — the task's own text at its version, and today's built-in text for a
     * built-in one, whose text ships with the release (only its hash is recorded). A key whose kept version is gone, or no
     * longer passes [PromptTemplateRenderer.problems], reads the project's now, said once per task and key in the server's
     * log; the run records the template it actually got. A task with no snapshot reads its project's, as [forProject].
     */
    override fun forTask(task: DeliveryTask): PromptTemplates {
        val live = forProject(task.projectId)
        val taskId = task.id ?: return live
        val snapshot = kept?.current(taskId) ?: return live
        val pins = kept.promptsOf(snapshot)
        val orgId = task.projectId?.let { projects.findById(it).orElse(null)?.orgId }
        return PromptTemplates(
            PromptKey.entries.map { key ->
                val pin = pins[key.name]
                pinned(key, pin, live[key], orgId, task.projectId, taskId)
                    ?: live[key].also { reportUnkept(taskId, snapshot.version, key, pin, it) }
            },
        )
    }

    /**
     * [key]'s template as [pin] names it: [live] itself when the pin is the very template the project reads now, today's
     * built-in text for a built-in one, else the kept version's row — a level's, or task [taskId]'s own text — when it is
     * still there and usable. Null when it cannot be given — no pin, no such row, or a text this release refuses.
     */
    private fun pinned(
        key: PromptKey,
        pin: TemplateUse?,
        live: PromptTemplate,
        orgId: UUID?,
        projectId: UUID?,
        taskId: UUID,
    ): PromptTemplate? {
        if (pin == null) return null
        if (pin.source == live.source && pin.version == live.version) return live
        if (pin.source == PromptSource.BUILTIN) return PromptTemplate(key, PromptTemplateCatalog.builtin(key), PromptSource.BUILTIN, null)
        val version = pin.version ?: return null
        if (pin.source == PromptSource.TASK) {
            val row = taskTexts?.findByTaskIdAndPromptKeyAndVersion(taskId, key.name, version) ?: return null
            return usable(key, row.body, version, "task $taskId")?.let { body -> PromptTemplate(key, body, PromptSource.TASK, version) }
        }
        val org = orgId ?: return null
        val row =
            when (pin.source) {
                PromptSource.PROJECT -> projectId?.let { rows.findByOrgIdAndProjectIdAndPromptKeyAndVersion(org, it, key.name, version) }
                PromptSource.ORG -> rows.findByOrgIdAndProjectIdIsNullAndPromptKeyAndVersion(org, key.name, version)
                PromptSource.BUILTIN, PromptSource.TASK -> null
            } ?: return null
        val scope = if (pin.source == PromptSource.PROJECT) "project $projectId" else "organization $org"
        return usable(key, row.body, row.version, scope)?.let { body -> PromptTemplate(key, body, pin.source, row.version) }
    }

    /** A kept template [taskId]'s sessions cannot be given, so they read [used] — the project's now; said once per task and key. */
    private fun reportUnkept(
        taskId: UUID,
        settingsVersion: Int,
        key: PromptKey,
        pin: TemplateUse?,
        used: PromptTemplate,
    ) {
        if (!reported.add("task $taskId/${key.name}")) return
        val keptOne = pin?.let { listOfNotNull(it.source.name, it.version?.let { v -> "v$v" }).joinToString(" ") } ?: "none recorded"
        val usedOne = listOfNotNull(used.source.name, used.version?.let { "v$it" }).joinToString(" ")
        logger.warn {
            "prompts: the ${key.name} template task $taskId keeps from its settings v$settingsVersion ($keptOne) cannot be used — " +
                "its sessions read the project's ($usedOne) instead."
        }
    }

    /** [orgId]'s templates, and — [projectId] not null — its project's over them. */
    fun resolve(
        orgId: UUID,
        projectId: UUID?,
    ): PromptTemplates = resolve(orgId, projectId, rows.findCurrent(orgId, projectId ?: Tenant.NO_PROJECT))

    /** [resolve] over the [current] rows of both levels, as [PromptTemplateRowRepository.findCurrent] reads them. */
    fun resolve(
        orgId: UUID,
        projectId: UUID?,
        current: List<PromptTemplateRow>,
    ): PromptTemplates {
        val ofOrg = current.filter { it.projectId == null }.associateBy { it.promptKey }
        val ofProject = current.filter { projectId != null && it.projectId == projectId }.associateBy { it.promptKey }
        return PromptTemplates(
            PromptKey.entries.map { key ->
                level(key, ofProject[key.name], PromptSource.PROJECT, "project $projectId")
                    ?: level(key, ofOrg[key.name], PromptSource.ORG, "organization $orgId")
                    ?: PromptTemplate(key, PromptTemplateCatalog.builtin(key), PromptSource.BUILTIN, null)
            },
        )
    }

    /** [row] as [source]'s template of [key], when it is one a session can be given ([usable]). */
    private fun level(
        key: PromptKey,
        row: PromptTemplateRow?,
        source: PromptSource,
        scope: String,
    ): PromptTemplate? = row?.let { usable(key, it.body, it.version, scope) }?.let { body -> PromptTemplate(key, body, source, row.version) }

    /** [scope]'s [body] of [key], version [version], when it is one a session can be given: present (not a reset) and still valid. */
    private fun usable(
        key: PromptKey,
        body: String?,
        version: Int,
        scope: String,
    ): String? {
        if (body == null) return null
        val problems = PromptTemplateRenderer.problems(key, body)
        if (problems.isEmpty()) return body
        if (reported.add("$scope/${key.name}/$version")) {
            logger.warn {
                "prompts: the ${key.name} template of $scope (version $version) cannot be used — ${problems.joinToString(" ")} " +
                    "Its sessions read the level above until it is saved again."
            }
        }
        return null
    }
}
