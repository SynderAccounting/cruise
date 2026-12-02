package com.synder.cruise.skills.repository

import com.synder.cruise.delivery.domain.DeliveryPhase
import com.synder.cruise.skills.domain.MappedSkill
import com.synder.cruise.skills.domain.PhaseSkillMapping
import com.synder.cruise.skills.domain.SkillMode
import com.synder.cruise.skills.domain.SkillStatus
import com.synder.cruise.skills.domain.SkillUse
import java.sql.ResultSet
import java.util.UUID
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Repository

/**
 * The phases of each project that offer or require a skill (`project_phase_skills`). The table has no entity: every
 * statement names the project — or, for the organization's own page, the organization — itself, so no tenant is needed
 * and none filters it. A skill's or a project's deletion takes its rows with it.
 */
@Repository
class ProjectPhaseSkillRepository(
    private val jdbc: JdbcTemplate,
) {
    /** The mapping of [projectId], each row with its skill as it is now, in phase order and by name. */
    fun findMapped(projectId: UUID): List<MappedSkill> =
        jdbc
            .query(
                """
                SELECT m.phase, m.mode, s.id, s.name, s.description, s.collection_id, c.name AS collection, s.path, s.status,
                       s.needs_tests, s.has_scripts
                FROM project_phase_skills m
                JOIN skills s ON s.id = m.skill_id
                JOIN skill_collections c ON c.id = s.collection_id
                WHERE m.project_id = ?
                """.trimIndent(),
                { rs, _ -> mapped(rs) },
                projectId,
            ).sortedWith(compareBy<MappedSkill> { it.phase.ordinal }.thenBy { it.name.lowercase() })

    /** Replaces the whole mapping of [projectId], a project of [orgId], with [mappings]; in the caller's transaction. */
    fun replace(
        orgId: UUID,
        projectId: UUID,
        mappings: List<PhaseSkillMapping>,
    ) {
        jdbc.update("DELETE FROM project_phase_skills WHERE project_id = ?", projectId)
        if (mappings.isEmpty()) return
        jdbc.batchUpdate(
            "INSERT INTO project_phase_skills (org_id, project_id, phase, skill_id, mode) VALUES (?, ?, ?, ?, ?)",
            mappings.map { arrayOf<Any>(orgId, projectId, it.phase.name, it.skillId, it.mode.name) },
        )
    }

    /** Takes collection [collectionId]'s skills from the phases of every project but [kept]; in the caller's transaction. */
    fun dropUsesOutside(
        collectionId: UUID,
        kept: Collection<UUID>,
    ) {
        val outside = if (kept.isEmpty()) "" else " AND m.project_id NOT IN (${kept.joinToString(", ") { "?" }})"
        jdbc.update(
            "DELETE FROM project_phase_skills m USING skills s WHERE s.id = m.skill_id AND s.collection_id = ?$outside",
            collectionId,
            *kept.toTypedArray(),
        )
    }

    /** Every use of a skill of [orgId] by one of its projects that is not archived, by project name and phase. */
    fun usesIn(orgId: UUID): List<SkillUse> =
        jdbc
            .query(
                """
                SELECT m.skill_id, m.project_id, p.name, m.phase, m.mode
                FROM project_phase_skills m
                JOIN projects p ON p.id = m.project_id
                WHERE m.org_id = ? AND p.org_id = ? AND p.archived_at IS NULL
                """.trimIndent(),
                { rs, _ ->
                    SkillUse(
                        skillId = rs.getObject("skill_id", UUID::class.java),
                        projectId = rs.getObject("project_id", UUID::class.java),
                        projectName = rs.getString("name"),
                        phase = DeliveryPhase.valueOf(rs.getString("phase")),
                        mode = SkillMode.valueOf(rs.getString("mode")),
                    )
                },
                orgId,
                orgId,
            ).sortedWith(compareBy<SkillUse> { it.projectName.lowercase() }.thenBy { it.phase.ordinal })

    private fun mapped(rs: ResultSet) =
        MappedSkill(
            phase = DeliveryPhase.valueOf(rs.getString("phase")),
            mode = SkillMode.valueOf(rs.getString("mode")),
            skillId = rs.getObject("id", UUID::class.java),
            name = rs.getString("name"),
            description = rs.getString("description"),
            collectionId = rs.getObject("collection_id", UUID::class.java),
            collection = rs.getString("collection"),
            path = rs.getString("path"),
            status = SkillStatus.valueOf(rs.getString("status")),
            needsTests = rs.getBoolean("needs_tests"),
            hasScripts = rs.getBoolean("has_scripts"),
        )
}
