package com.synder.cruise.security.service

import com.synder.cruise.security.domain.Role
import com.synder.cruise.security.dto.ProjectAccessChange
import com.synder.cruise.security.repository.RoleRepository
import com.synder.cruise.tenancy.domain.OrgMember
import com.synder.cruise.tenancy.domain.Project
import com.synder.cruise.tenancy.domain.ProjectMember
import com.synder.cruise.tenancy.repository.ProjectMemberRepository
import java.util.UUID
import org.springframework.stereotype.Component

/**
 * The one way a person's access to projects is written, for both pages that write it: the Members page's change of a person
 * ([MemberService], a MANAGER's, any project of the organization) and a project's People page ([ProjectPeopleService], a
 * MANAGER's, the project's PROJECT_MANAGER's or LEAD's, that project alone). Each caller checks the change first — the projects
 * live ones of the organization, the roles project roles ([ProjectGrants]) — and holds the organization's row lock, so two
 * writes of one person's access take turns; written here, the two pages give access, set roles and take them away alike.
 */
@Component
class ProjectAccessWrites(
    private val projectMembers: ProjectMemberRepository,
    private val roles: RoleRepository,
) {
    /**
     * Each project of [changes] given to [member] with exactly its roles, or taken away — of the [live] projects, which the
     * caller checked [changes] against; a row made now is [addedBy]'s. What changed, project by project.
     */
    fun apply(
        member: OrgMember,
        changes: List<ProjectAccessChange>,
        live: List<Project>,
        addedBy: () -> UUID?,
    ): ProjectAccessWritten {
        if (changes.isEmpty()) return ProjectAccessWritten(emptyList(), taken = false)
        val names = live.associate { it.id!! to it.name }
        val held = accessOf(member, live).associateBy { it.projectId }
        val by by lazy(addedBy)
        var taken = false
        val notes =
            changes.mapNotNull { change ->
                val project = names.getValue(change.projectId)
                val row = held[change.projectId]
                when {
                    !change.access ->
                        row?.let {
                            projectMembers.delete(it)
                            taken = true
                            "$project: access removed"
                        }
                    row == null -> {
                        val given = rolesOf(change.roles)
                        projectMembers.save(ProjectMember(projectId = change.projectId, memberId = member.id!!, addedBy = by, roles = given))
                        "$project: access ${rolesText(change.roles)}"
                    }
                    else ->
                        setRoles(row, change.roles)?.let { (text, removed) ->
                            if (removed) taken = true
                            "$project $text"
                        }
                }
            }
        return ProjectAccessWritten(notes, taken)
    }

    /** [member]'s access to the [live] projects, with its roles, in one statement. */
    fun accessOf(
        member: OrgMember,
        live: List<Project>,
    ): List<ProjectMember> = if (live.isEmpty()) emptyList() else projectMembers.findWithRoles(member.id!!, live.map { it.id!! })

    /**
     * [row]'s roles become exactly [wanted]; what changed, as "+QA −DEVELOPER", and whether a role was taken away — or null
     * when nothing did.
     */
    private fun setRoles(
        row: ProjectMember,
        wanted: List<String>,
    ): Pair<String, Boolean>? {
        val now = row.roles.map { it.name }.toSet()
        val added = wanted.distinct().filter { it !in now }.sorted()
        val removed = now.filter { it !in wanted }.sorted()
        if (added.isEmpty() && removed.isEmpty()) return null
        row.roles.removeIf { it.name in removed }
        added.forEach { row.roles.add(role(it)) }
        projectMembers.save(row)
        return (added.map { "+$it" } + removed.map { "−$it" }).joinToString(" ") to removed.isNotEmpty()
    }

    private fun rolesOf(names: List<String>): MutableSet<Role> = names.distinct().map(::role).toMutableSet()

    private fun rolesText(names: List<String>): String = if (names.isEmpty()) "with no role" else "as ${names.distinct().sorted().joinToString(", ")}"

    private fun role(name: String): Role = roles.findByName(name) ?: error("Role '$name' is not defined in this portal")
}
