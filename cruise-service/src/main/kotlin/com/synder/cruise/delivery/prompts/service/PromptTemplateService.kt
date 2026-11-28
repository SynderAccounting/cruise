package com.synder.cruise.delivery.prompts.service

import com.synder.cruise.audit.AuditNote
import com.synder.cruise.audit.Audited
import com.synder.cruise.delivery.prompts.PromptKey
import com.synder.cruise.delivery.prompts.PromptSource
import com.synder.cruise.delivery.prompts.PromptTemplateCatalog
import com.synder.cruise.delivery.prompts.PromptTemplateConflict
import com.synder.cruise.delivery.prompts.PromptTemplateInvalid
import com.synder.cruise.delivery.prompts.PromptTemplateRenderer
import com.synder.cruise.delivery.prompts.PromptTemplates
import com.synder.cruise.delivery.prompts.domain.PromptTemplateRow
import com.synder.cruise.delivery.prompts.dto.BaseVersion
import com.synder.cruise.delivery.prompts.dto.EffectivePromptView
import com.synder.cruise.delivery.prompts.dto.OwnPromptView
import com.synder.cruise.delivery.prompts.dto.PromptLevel
import com.synder.cruise.delivery.prompts.dto.PromptPlaceholderView
import com.synder.cruise.delivery.prompts.dto.PromptPreviewRequest
import com.synder.cruise.delivery.prompts.dto.PromptPreviewResponse
import com.synder.cruise.delivery.prompts.dto.PromptTemplateVersionView
import com.synder.cruise.delivery.prompts.dto.PromptTemplateView
import com.synder.cruise.delivery.prompts.repository.PromptTemplateRowRepository
import com.synder.cruise.delivery.service.DeliveryService
import com.synder.cruise.security.Caller
import com.synder.cruise.security.domain.Roles
import com.synder.cruise.security.repository.UserRepository
import com.synder.cruise.shared.exception.NotFoundException
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TenantSource
import com.synder.cruise.tenancy.repository.ProjectRepository
import java.util.UUID
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.security.access.AccessDeniedException
import org.springframework.stereotype.Service

/**
 * The Prompts pages: a level's templates with where each comes from, a new version saved, a level reset to follow the one
 * above, a level's history, and a preview of a task's prompt with an unsaved draft.
 *
 * The PROJECT level is the open project's (the request's tenant): every member of it reads it; a MANAGER, or a LEAD of the
 * project, writes it. The ORG level is the organization's, a MANAGER's to read and write. Each save and reset is one audited
 * action of the organization's log, naming the project — or the organization — it changed.
 */
@Service
class PromptTemplateService(
    private val rows: PromptTemplateRowRepository,
    private val promptTemplateResolverService: PromptTemplateResolverService,
    private val tenants: TenantSource,
    private val users: UserRepository,
    private val projects: ProjectRepository,
    private val deliveryService: DeliveryService,
) {
    fun views(level: PromptLevel): List<PromptTemplateView> {
        val scope = scopeOf(level)
        val current = currentRows(scope)
        val names = namesOf(current.mapNotNull { it.createdBy })
        val effective = promptTemplateResolverService.resolve(scope.orgId, scope.projectId, current)
        return PromptKey.entries.map { view(it, scope, current, effective, names) }
    }

    fun view(
        key: PromptKey,
        level: PromptLevel,
    ): PromptTemplateView {
        val scope = scopeOf(level)
        val current = currentRows(scope)
        return view(
            key,
            scope,
            current,
            promptTemplateResolverService.resolve(scope.orgId, scope.projectId, current),
            namesOf(
                current.mapNotNull {
                    it.createdBy
                },
            ),
        )
    }

    /**
     * A new version of [key] at [level], from [body]. Refused 409 ([PromptTemplateConflict]) when [base] is given and the
     * level's own version is no longer it — somebody saved or reset it since the editor opened it — and 400
     * ([PromptTemplateInvalid]) when [PromptTemplateRenderer.problems] finds anything wrong with the text.
     */
    @Audited(action = "prompt-template-save", module = "prompts")
    fun save(
        key: PromptKey,
        level: PromptLevel,
        body: String?,
        base: BaseVersion? = null,
    ): PromptTemplateView {
        val scope = scopeOf(level)
        AuditNote.target(scope.targetEntity, scope.targetId)
        AuditNote.set("Saved the ${key.title} prompt of ${describe(scope)}")
        requireEditor(level)
        val current = currentRows(scope)
        requireUnchanged(scope, current, key, base)
        val text = PromptTemplateRenderer.normalize(body.orEmpty())
        val problems = PromptTemplateRenderer.problems(key, text)
        if (problems.isNotEmpty()) throw PromptTemplateInvalid(problems)
        val saved = insert(scope, current, key, text)
        AuditNote.set("Saved the ${key.title} prompt of ${describe(scope)} (version ${saved.version})")
        return view(key, level)
    }

    /**
     * [key] at [level] follows the level above again; its versions stay. Refused 409 like [save] when [base] is given and no
     * longer the level's own version; nothing of its own to reset — 404.
     */
    @Audited(action = "prompt-template-reset", module = "prompts")
    fun reset(
        key: PromptKey,
        level: PromptLevel,
        base: BaseVersion? = null,
    ): PromptTemplateView {
        val scope = scopeOf(level)
        AuditNote.target(scope.targetEntity, scope.targetId)
        AuditNote.set("Reset the ${key.title} prompt of ${describe(scope)}")
        requireEditor(level)
        val current = currentRows(scope)
        requireUnchanged(scope, current, key, base)
        if (ownRow(scope, current, key)?.body == null) {
            throw NotFoundException("The ${key.title} prompt of ${describe(scope)} has no text of its own to reset")
        }
        val saved = insert(scope, current, key, null)
        AuditNote.set("Reset the ${key.title} prompt of ${describe(scope)} (version ${saved.version})")
        return view(key, level)
    }

    fun history(
        key: PromptKey,
        level: PromptLevel,
    ): List<PromptTemplateVersionView> {
        val scope = scopeOf(level)
        val versions =
            if (scope.projectId == null) {
                rows.findByOrgIdAndProjectIdIsNullAndPromptKeyOrderByVersionDesc(scope.orgId, key.name)
            } else {
                rows.findByOrgIdAndProjectIdAndPromptKeyOrderByVersionDesc(scope.orgId, scope.projectId, key.name)
            }
        val names = namesOf(versions.mapNotNull { it.createdBy })
        return versions.map { PromptTemplateVersionView(it.version, it.body, it.createdBy?.let(names::get), it.createdAt) }
    }

    /**
     * The whole prompt task [request]'s next session of [key] would read, with the open project's templates — and, given a
     * [PromptPreviewRequest.body], that draft in place of [key]'s, rendered whatever is wrong with it: [PromptPreviewResponse.problems]
     * says what saving it would refuse. The text is what a task starting now would get.
     */
    fun preview(
        key: PromptKey,
        request: PromptPreviewRequest,
    ): PromptPreviewResponse {
        val scope = scopeOf(PromptLevel.PROJECT)
        val taskId = requireNotNull(request.taskId) { "Pick a task of this project to preview the prompt on" }
        val draft = request.body?.let(PromptTemplateRenderer::normalize)
        val resolved = promptTemplateResolverService.resolve(scope.orgId, scope.projectId)
        val templates = draft?.let { resolved.withDraft(key, it, PromptSource.PROJECT) } ?: resolved
        val problems = draft?.let { PromptTemplateRenderer.problems(key, it) }.orEmpty()
        val prompt = deliveryService.previewPhasePrompt(taskId, key.phase, templates)
        return PromptPreviewResponse(prompt, problems)
    }

    private fun view(
        key: PromptKey,
        scope: Scope,
        current: List<PromptTemplateRow>,
        effective: PromptTemplates,
        names: Map<UUID, String>,
    ): PromptTemplateView {
        val used = effective[key]
        val from =
            when (used.source) {
                PromptSource.PROJECT -> current.firstOrNull { it.projectId != null && it.promptKey == key.name }
                PromptSource.ORG -> current.firstOrNull { it.projectId == null && it.promptKey == key.name }
                // A level's templates are never a task's own text.
                PromptSource.BUILTIN, PromptSource.TASK -> null
            }
        val own =
            ownRow(scope, current, key)?.let { row ->
                row.body?.let { body ->
                    OwnPromptView(row.version, body, row.createdBy?.let(names::get), row.createdAt, PromptTemplateRenderer.problems(key, body))
                }
            }
        val builtin = PromptTemplateCatalog.builtin(key)
        return PromptTemplateView(
            key = key.name,
            title = key.title,
            description = key.description,
            placeholders = key.placeholders.map { PromptPlaceholderView(it.name, it.required, it.description) },
            effective = EffectivePromptView(used.source, used.version, used.body, from?.createdBy?.let(names::get), from?.createdAt),
            own = own,
            builtin = builtin,
            differsFromBuiltin = used.body != builtin,
            canEdit = mayEdit(scope.level),
        )
    }

    /** The current row of [key] at [scope]'s own level — a text or a reset — or null when it never had one. */
    private fun ownRow(
        scope: Scope,
        current: List<PromptTemplateRow>,
        key: PromptKey,
    ): PromptTemplateRow? = current.firstOrNull { it.projectId == scope.projectId && it.promptKey == key.name }

    /** The highest version of every key at [scope]'s level and, for a project, at its organization's. */
    private fun currentRows(scope: Scope): List<PromptTemplateRow> = rows.findCurrent(scope.orgId, scope.projectId ?: Tenant.NO_PROJECT)

    /**
     * [base], when the request gave one, is still the level's own version of [key]: the version of its current text, none
     * when it has none (no row, or a reset).
     */
    private fun requireUnchanged(
        scope: Scope,
        current: List<PromptTemplateRow>,
        key: PromptKey,
        base: BaseVersion?,
    ) {
        if (base == null) return
        val own = ownRow(scope, current, key)?.takeIf { it.body != null }?.version
        if (own != base.version) throw PromptTemplateConflict()
    }

    /** The next version of [key] at [scope]'s level after the [current] one; a save at the same moment loses the race — 409. */
    private fun insert(
        scope: Scope,
        current: List<PromptTemplateRow>,
        key: PromptKey,
        body: String?,
    ): PromptTemplateRow {
        val next = (ownRow(scope, current, key)?.version ?: 0) + 1
        val author = Caller.email()?.let(users::findByEmail)?.id
        return try {
            rows.saveAndFlush(PromptTemplateRow(scope.orgId, scope.projectId, key.name, next, body, author))
        } catch (_: DataIntegrityViolationException) {
            throw PromptTemplateConflict()
        }
    }

    private fun requireEditor(level: PromptLevel) {
        if (!mayEdit(level)) {
            throw AccessDeniedException(
                when (level) {
                    PromptLevel.PROJECT ->
                        "Only a manager of the organization, or a Lead or Project Manager of the project, changes the project's prompts"
                    PromptLevel.ORG -> "Only a manager of the organization changes its prompts"
                },
            )
        }
    }

    /**
     * Where a request at [level] reads and writes: the open project — refused without one — which only a MANAGER of the
     * organization, or a LEAD or PROJECT_MANAGER of the project, reaches here, and a demo account to read it, or the
     * organization, which only its MANAGER reaches. A request of
     * nobody in an organization reaches neither. Everyone else in the project sees a prompt only as it was applied: the exact
     * prompt each session of a task started with, on the task's Prompts tab (`GET /api/delivery/{taskId}/prompts/{executionId}`).
     */
    private fun scopeOf(level: PromptLevel): Scope {
        val tenant =
            tenants.current()?.takeUnless { it.isPlatform }
                ?: throw AccessDeniedException("Prompts belong to an organization, and you are in none")
        return when (level) {
            PromptLevel.PROJECT -> {
                if (!mayEdit(level) && !Caller.isDemo()) {
                    throw AccessDeniedException(
                        "Only a manager of the organization, or a Lead or Project Manager of the project, reads and changes the project's prompts",
                    )
                }
                Scope(
                    level,
                    tenant.orgId,
                    requireNotNull(tenant.projectId) { "Open a project first: its prompts are read and changed in it" },
                )
            }
            PromptLevel.ORG -> {
                if (!Caller.isManager()) throw AccessDeniedException("Only a manager of the organization reads and changes its prompts")
                Scope(level, tenant.orgId, null)
            }
        }
    }

    private fun describe(scope: Scope): String =
        scope.projectId?.let { id -> "project ${projects.findById(id).orElse(null)?.key ?: id}" } ?: "the organization"

    private fun namesOf(ids: Collection<UUID>): Map<UUID, String> =
        if (ids.isEmpty()) emptyMap() else users.findAllById(ids.toSet()).associate { it.id!! to it.email }

    private data class Scope(
        val level: PromptLevel,
        val orgId: UUID,
        val projectId: UUID?,
    ) {
        val targetEntity: String get() = if (projectId == null) AuditNote.ORGANIZATION else PROJECT_TARGET
        val targetId: UUID get() = projectId ?: orgId
    }

    companion object {
        /** The `target_entity` of a project's prompt saved or reset. */
        private const val PROJECT_TARGET = "project"

        /**
         * Whether the caller writes [level]'s prompts: a project's — the open one's — a MANAGER of the organization, or a LEAD or
         * PROJECT_MANAGER of the project; the organization's, its MANAGER.
         */
        fun mayEdit(level: PromptLevel): Boolean =
            when (level) {
                PromptLevel.PROJECT -> Caller.isManager() || Caller.hasRole(Roles.LEAD) || Caller.hasRole(Roles.PROJECT_MANAGER)
                PromptLevel.ORG -> Caller.isManager()
            }
    }
}
