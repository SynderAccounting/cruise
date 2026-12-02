package com.synder.cruise.skills.service

import com.synder.cruise.security.Caller
import com.synder.cruise.skills.domain.PhaseList
import com.synder.cruise.skills.dto.MarkSkillRequest
import com.synder.cruise.skills.dto.SkillCollectionResponse
import com.synder.cruise.skills.repository.SkillCollectionRepository
import com.synder.cruise.skills.repository.SkillRepository
import java.util.UUID
import org.springframework.stereotype.Service
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate

/**
 * The marks an organization's managers give one of its skills once it is installed: whether it is built around running
 * tests, and the phases they suggest it for ([SkillMarks]). An update of its collection keeps them, by the skill's name.
 */
@Service
class SkillMarkService(
    private val collections: SkillCollectionRepository,
    private val skills: SkillRepository,
    private val view: SkillLibraryView,
    private val lock: SkillLibraryLock,
    transactionManager: PlatformTransactionManager,
) {
    private val transaction = TransactionTemplate(transactionManager)

    /** Marks skill [skillId] of collection [id] of [orgId] as [request] says — what it leaves out stays — and answers the collection. */
    fun mark(
        orgId: UUID,
        id: UUID,
        skillId: UUID,
        request: MarkSkillRequest,
    ): SkillCollectionResponse {
        Caller.refuseDemo()
        val phases = request.suggestedPhases?.let(SkillMarks::phasesOf)
        return lock.locked(orgId) {
            collections.findByIdAndOrgId(id, orgId) ?: throw SkillRefusal.notFound(id)
            transaction.executeWithoutResult {
                val skill = skills.findById(skillId).orElse(null)?.takeIf { it.collectionId == id } ?: throw SkillRefusal.unknownSkill(skillId)
                request.needsTests?.let { skill.needsTests = it }
                phases?.let { skill.suggestedPhases = PhaseList.textOf(it) }
            }
            view.collection(orgId, id)
        }
    }
}
