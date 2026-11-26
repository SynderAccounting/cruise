package com.synder.cruise.delivery.prompts.service

import com.synder.cruise.delivery.prompts.PromptKey
import com.synder.cruise.delivery.prompts.PromptSource
import com.synder.cruise.delivery.prompts.PromptTemplate
import com.synder.cruise.delivery.prompts.PromptTemplateCatalog
import com.synder.cruise.delivery.prompts.PromptTemplates
import com.synder.cruise.delivery.prompts.TemplateUse
import com.synder.cruise.delivery.prompts.domain.PromptTemplateRow
import com.synder.cruise.delivery.prompts.repository.PromptTemplateRowRepository
import com.synder.cruise.tenancy.repository.ProjectRepository
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock

/** Project, then organization, then the code's own — and a stored text the portal can no longer use is passed over. */
class PromptTemplateResolverServiceTest {
    private val org = UUID.randomUUID()
    private val project = UUID.randomUUID()
    private val resolver = PromptTemplateResolverService(mock(PromptTemplateRowRepository::class.java), mock(ProjectRepository::class.java))

    private fun row(
        key: PromptKey,
        version: Int,
        body: String?,
        projectId: UUID? = null,
    ) = PromptTemplateRow(org, projectId, key.name, version, body)

    private val orgRules = "ORG RULES"
    private val projectRules = "PROJECT RULES"

    @Test
    fun `with nothing stored every key is the code's own`() {
        val templates = resolver.resolve(org, project, emptyList())

        for (key in PromptKey.entries) {
            assertThat(templates[key]).isEqualTo(PromptTemplate(key, PromptTemplateCatalog.builtin(key), PromptSource.BUILTIN, null))
        }
    }

    @Test
    fun `the project's own template wins over the organization's, which wins over the code's`() {
        val templates =
            resolver.resolve(
                org,
                project,
                listOf(
                    row(PromptKey.PROJECT_RULES, 3, orgRules),
                    row(PromptKey.PROJECT_RULES, 2, projectRules, project),
                    row(PromptKey.PLAN, 1, planBody()),
                ),
            )

        assertThat(templates[PromptKey.PROJECT_RULES]).isEqualTo(PromptTemplate(PromptKey.PROJECT_RULES, projectRules, PromptSource.PROJECT, 2))
        assertThat(templates[PromptKey.PLAN].source to templates[PromptKey.PLAN].version).isEqualTo(PromptSource.ORG to 1)
        assertThat(templates.uses(listOf(PromptKey.PLAN, PromptKey.RESEARCH)))
            .isEqualTo(mapOf("PLAN" to TemplateUse(PromptSource.ORG, 1), "RESEARCH" to TemplateUse(PromptSource.BUILTIN, null)))
    }

    @Test
    fun `the organization's level ignores another project's rows`() {
        val templates = resolver.resolve(org, null, listOf(row(PromptKey.PROJECT_RULES, 1, projectRules, project)))

        assertThat(templates[PromptKey.PROJECT_RULES].source).isEqualTo(PromptSource.BUILTIN)
    }

    @Test
    fun `a reset follows the level above`() {
        val templates =
            resolver.resolve(org, project, listOf(row(PromptKey.PROJECT_RULES, 1, orgRules), row(PromptKey.PROJECT_RULES, 4, null, project)))

        assertThat(templates[PromptKey.PROJECT_RULES]).isEqualTo(PromptTemplate(PromptKey.PROJECT_RULES, orgRules, PromptSource.ORG, 1))
    }

    /** A later release made a placeholder REQUIRED that a stored text lacks: its sessions read the level above, and the run says so. */
    @Test
    fun `a stored template that is no longer valid is passed over for the level above`() {
        val broken = planBody().replace("{{DOCUMENT_FILING}}", "")
        val templates =
            resolver.resolve(org, project, listOf(row(PromptKey.PLAN, 7, broken, project), row(PromptKey.RESEARCH, 2, "no placeholders at all")))

        assertThat(templates[PromptKey.PLAN].source to templates[PromptKey.PLAN].version).isEqualTo(PromptSource.BUILTIN to null)
        assertThat(templates[PromptKey.RESEARCH].body).isEqualTo(PromptTemplateCatalog.builtin(PromptKey.RESEARCH))
        // Asked again — the warning is logged once — the answer is the same.
        assertThat(
            resolver.resolve(org, project, listOf(row(PromptKey.PLAN, 7, broken, project)))[PromptKey.PLAN].source,
        ).isEqualTo(PromptSource.BUILTIN)
    }

    @Test
    fun `no project means the code's own templates`() {
        assertThat(resolver.forProject(null)).isSameAs(PromptTemplates.BUILT_IN)
    }

    private fun planBody() = PromptTemplateCatalog.builtin(PromptKey.PLAN).replace("You are a Cruise Developer", "You are our planner")
}
