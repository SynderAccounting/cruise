package com.synder.cruise.skills.service

import com.synder.cruise.security.Caller
import com.synder.cruise.skills.domain.CollectionAccess
import com.synder.cruise.skills.dto.SkillCollectionResponse
import com.synder.cruise.skills.repository.ProjectPhaseSkillRepository
import com.synder.cruise.skills.repository.SkillCollectionProjectRepository
import com.synder.cruise.skills.repository.SkillCollectionRepository
import java.util.UUID
import mu.KotlinLogging
import org.springframework.stereotype.Service
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate

private val logger = KotlinLogging.logger {}

/**
 * The projects a collection of an organization's skills is for: all of them, or those its managers choose. A project it is
 * no longer for loses its phases' uses of the collection's skills, and its sessions stop seeing the collection's files.
 */
@Service
class CollectionProjectsService(
    private val collections: SkillCollectionRepository,
    private val access: SkillCollectionProjectRepository,
    private val mappings: ProjectPhaseSkillRepository,
    private val view: SkillLibraryView,
    private val lock: SkillLibraryLock,
    private val accessCheck: CollectionAccessCheck,
    transactionManager: PlatformTransactionManager,
) {
    private val transaction = TransactionTemplate(transactionManager)

    /**
     * Makes collection [id] for the projects [forProjects] names. A project it is no longer for loses its phases' uses of the
     * collection's skills, and its sessions stop seeing the collection's files.
     */
    fun share(
        orgId: UUID,
        id: UUID,
        forProjects: CollectionAccess,
    ): SkillCollectionResponse {
        Caller.refuseDemo()
        return lock.locked(orgId) {
            val collection = collections.findByIdAndOrgId(id, orgId) ?: throw SkillRefusal.notFound(id)
            val checked = accessCheck.checked(orgId, forProjects)
            transaction.executeWithoutResult {
                collections.findById(id).ifPresent { it.allProjects = checked.allProjects }
                access.replace(id, checked.projectIds)
                if (!checked.allProjects) mappings.dropUsesOutside(id, checked.projectIds)
            }
            logger.info {
                "Collection ${collection.name} ($id) of organization $orgId is for ${if (checked.allProjects) "all projects" else checked.projectIds}"
            }
            view.collection(orgId, id)
        }
    }
}
