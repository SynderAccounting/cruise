package com.synder.cruise.skills.repository

import com.synder.cruise.skills.domain.Skill
import java.util.UUID
import org.springframework.data.jpa.repository.JpaRepository

interface SkillRepository : JpaRepository<Skill, UUID> {
    fun findByOrgId(orgId: UUID): List<Skill>

    fun findByCollectionId(collectionId: UUID): List<Skill>

    fun findByCollectionIdIn(collectionIds: Collection<UUID>): List<Skill>
}
