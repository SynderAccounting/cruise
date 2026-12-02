package com.synder.cruise.skills.repository

import com.synder.cruise.skills.domain.SkillProject
import java.util.UUID
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Repository

/**
 * The projects a collection of skills is for, when it is not for all of its organization's (`skill_collection_projects`).
 * The table has no entity: every statement names the collection or the organization itself, so no tenant filters it. A
 * collection's or a project's deletion takes its rows with it.
 */
@Repository
class SkillCollectionProjectRepository(
    private val jdbc: JdbcTemplate,
) {
    /** The live projects each of [orgId]'s collections lists, by collection, each by name. */
    fun listed(orgId: UUID): Map<UUID, List<SkillProject>> =
        jdbc
            .query(
                """
                SELECT a.collection_id, p.id, p.name
                FROM skill_collection_projects a
                JOIN skill_collections c ON c.id = a.collection_id
                JOIN projects p ON p.id = a.project_id
                WHERE c.org_id = ? AND p.archived_at IS NULL
                """.trimIndent(),
                { rs, _ ->
                    rs.getObject("collection_id", UUID::class.java) to SkillProject(rs.getObject("id", UUID::class.java), rs.getString("name"))
                },
                orgId,
            ).groupBy({ it.first }, { it.second })
            .mapValues { (_, projects) -> projects.sortedBy { it.name.lowercase() } }

    /** The collections of [orgId] project [projectId] may use: those for all its projects, and those that list it. */
    fun usableBy(
        orgId: UUID,
        projectId: UUID,
    ): Set<UUID> =
        jdbc
            .queryForList(
                """
                SELECT c.id FROM skill_collections c
                WHERE c.org_id = ?
                  AND (c.all_projects OR EXISTS (SELECT 1 FROM skill_collection_projects a WHERE a.collection_id = c.id AND a.project_id = ?))
                """.trimIndent(),
                UUID::class.java,
                orgId,
                projectId,
            ).filterNotNull()
            .toSet()

    /** Makes [projectIds] the projects collection [collectionId] lists; in the caller's transaction. */
    fun replace(
        collectionId: UUID,
        projectIds: Collection<UUID>,
    ) {
        jdbc.update("DELETE FROM skill_collection_projects WHERE collection_id = ?", collectionId)
        if (projectIds.isEmpty()) return
        jdbc.batchUpdate(
            "INSERT INTO skill_collection_projects (collection_id, project_id) VALUES (?, ?)",
            projectIds.map { arrayOf<Any>(collectionId, it) },
        )
    }
}
