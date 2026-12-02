package com.synder.cruise.skills.service

import com.synder.cruise.delivery.config.DeliverySettingsResolver
import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.delivery.engine.AuthMethod
import com.synder.cruise.delivery.engine.ClaudeEngine
import com.synder.cruise.delivery.engine.EngineChoice
import com.synder.cruise.delivery.engine.EngineSelector
import com.synder.cruise.skills.domain.PhaseSkillMapping
import com.synder.cruise.skills.domain.Skill
import com.synder.cruise.skills.domain.SkillMode
import com.synder.cruise.skills.domain.SkillStatus
import com.synder.cruise.skills.dto.PhaseSkillRequest
import com.synder.cruise.skills.dto.ProjectSkillsRequest
import com.synder.cruise.skills.repository.ProjectPhaseSkillRepository
import com.synder.cruise.skills.repository.SkillCollectionProjectRepository
import com.synder.cruise.skills.repository.SkillCollectionRepository
import com.synder.cruise.skills.repository.SkillRepository
import com.synder.cruise.tenancy.Tenant
import com.synder.cruise.tenancy.TenantContext
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.mockito.ArgumentMatchers.any
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito.doThrow
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.Mockito.`when`
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.http.HttpStatus
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.SimpleTransactionStatus

/**
 * A project's Phases & skills read and saved: only the skills of the collections the project may use are read, and only the
 * skills a mapping names — never every skill of the organization. A mapping saved while an update of a collection removes
 * a skill it gives is turned away by the database, and the person is told what happened and what to do — not answered with
 * a server error.
 */
class ProjectSkillsServiceTest {
    private val orgId = UUID.randomUUID()
    private val projectId = UUID.randomUUID()
    private val collectionId = UUID.randomUUID()
    private val skillId = UUID.randomUUID()
    private val tenant = Tenant(orgId, projectId, "acme-web")

    private val mappings = mock(ProjectPhaseSkillRepository::class.java)
    private val skills = mock(SkillRepository::class.java)
    private val directories = mock(SkillDirectories::class.java)
    private val access = mock(SkillCollectionProjectRepository::class.java)
    private val engines = mock(EngineSelector::class.java)
    private val transactions =
        mock(PlatformTransactionManager::class.java).also { `when`(it.getTransaction(any())).thenReturn(SimpleTransactionStatus()) }

    private val service =
        ProjectSkillsService(
            mappings,
            skills,
            mock(SkillCollectionRepository::class.java),
            access,
            directories,
            mock(DeliverySettingsResolver::class.java),
            engines,
            transactions,
        )

    private val skill =
        Skill(
            orgId = orgId,
            collectionId = collectionId,
            name = "investigate",
            description = null,
            path = "investigate",
            hasScripts = false,
            status = SkillStatus.READY,
            id = skillId,
        )

    @Test
    fun `the page reads only the skills of the collections the project may use`() {
        `when`(access.usableBy(orgId, projectId)).thenReturn(setOf(collectionId))
        `when`(skills.findByCollectionIdIn(setOf(collectionId))).thenReturn(listOf(skill))
        `when`(engines.resolveLive(anyString())).thenReturn(EngineChoice(ClaudeEngine({}) { "claude" }, null, AuthMethod.SUBSCRIPTION))

        val view = TenantContext.run(tenant) { service.view(canEdit = true) }

        assertThat(view.available.map { it.name }).containsExactly("investigate")
        verify(skills, never()).findByOrgId(orgId)
    }

    @Test
    fun `a skill removed by an update while the mapping is saved is refused, saying to reload`() {
        `when`(skills.findAllById(setOf(skillId))).thenReturn(listOf(skill))
        `when`(directories.inPlace(orgId, collectionId)).thenReturn(true)
        `when`(access.usableBy(orgId, projectId)).thenReturn(setOf(collectionId))
        val rows = listOf(PhaseSkillMapping(DeliveryPhase.RESEARCH, skillId, SkillMode.OFFER))
        doThrow(DataIntegrityViolationException("project_phase_skills_skill_id_fkey")).`when`(mappings).replace(orgId, projectId, rows)
        val request = ProjectSkillsRequest(mapOf("RESEARCH" to listOf(PhaseSkillRequest(skillId.toString()), null), "PLAN" to null))

        assertThatThrownBy { TenantContext.run(tenant) { service.replace(request) } }
            .isInstanceOfSatisfying(SkillRefusal::class.java) {
                assertThat(it.status).isEqualTo(HttpStatus.CONFLICT)
                assertThat(it.code).isEqualTo(SkillRefusal.SKILLS_CHANGED)
                assertThat(
                    it.message,
                ).isEqualTo("The organization's skills changed while this was saved: the page shows them as they are now, so save again")
            }
        verify(skills, never()).findByOrgId(orgId)
    }
}
