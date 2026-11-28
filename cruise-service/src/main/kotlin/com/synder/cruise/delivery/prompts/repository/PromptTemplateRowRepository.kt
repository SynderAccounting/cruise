package com.synder.cruise.delivery.prompts.repository

import com.synder.cruise.delivery.prompts.domain.PromptTemplateRow
import java.util.UUID
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param

interface PromptTemplateRowRepository : JpaRepository<PromptTemplateRow, UUID> {
    /**
     * The highest version of every key at the organization's level and at project [projectId]'s — for the organization's
     * alone, an id no project has ([com.synder.cruise.tenancy.Tenant.NO_PROJECT]).
     */
    @Query(
        value = """
            SELECT DISTINCT ON (project_id, prompt_key) *
            FROM prompt_templates
            WHERE org_id = :orgId AND (project_id IS NULL OR project_id = :projectId)
            ORDER BY project_id, prompt_key, version DESC
        """,
        nativeQuery = true,
    )
    fun findCurrent(
        @Param("orgId") orgId: UUID,
        @Param("projectId") projectId: UUID,
    ): List<PromptTemplateRow>

    /** Every version of [promptKey] at the organization's own level, newest first. */
    fun findByOrgIdAndProjectIdIsNullAndPromptKeyOrderByVersionDesc(
        orgId: UUID,
        promptKey: String,
    ): List<PromptTemplateRow>

    /** Every version of [promptKey] at a project's level, newest first. */
    fun findByOrgIdAndProjectIdAndPromptKeyOrderByVersionDesc(
        orgId: UUID,
        projectId: UUID,
        promptKey: String,
    ): List<PromptTemplateRow>

    /** Version [version] of [promptKey] at project [projectId]'s level — the one a task keeps; null when there is none such. */
    fun findByOrgIdAndProjectIdAndPromptKeyAndVersion(
        orgId: UUID,
        projectId: UUID,
        promptKey: String,
        version: Int,
    ): PromptTemplateRow?

    /** Version [version] of [promptKey] at the organization's own level — the one a task keeps; null when there is none such. */
    fun findByOrgIdAndProjectIdIsNullAndPromptKeyAndVersion(
        orgId: UUID,
        promptKey: String,
        version: Int,
    ): PromptTemplateRow?
}
