package com.synder.cruise.security.service

import com.synder.cruise.security.domain.Roles
import com.synder.cruise.tenancy.domain.Project
import java.util.UUID

/** The rule a grant of projects meets, wherever it is made: the Members page's changes, and an invitation's projects. */
internal object ProjectGrants {
    /**
     * Refuses [grants] — projects with the roles asked for in each — unless every project is a live one of the
     * organization, named once, and every role a project role.
     */
    fun requireValid(
        grants: List<Pair<UUID, List<String>>>,
        live: List<Project>,
    ) {
        val liveIds = live.mapTo(mutableSetOf()) { it.id!! }
        grants
            .groupingBy { it.first }
            .eachCount()
            .entries
            .firstOrNull { it.value > 1 }
            ?.let { throw IllegalArgumentException("Project ${it.key} is listed more than once") }
        grants.firstOrNull { it.first !in liveIds }?.let {
            throw IllegalArgumentException("Project ${it.first} is not a live project of this organization")
        }
        grants.flatMap { it.second }.firstOrNull { it !in Roles.PROJECT_ROLES }?.let {
            throw IllegalArgumentException("Role '$it' is not a project role — PROJECT_MANAGER, LEAD, DEVELOPER, QA or PRODUCT_OWNER")
        }
    }
}
