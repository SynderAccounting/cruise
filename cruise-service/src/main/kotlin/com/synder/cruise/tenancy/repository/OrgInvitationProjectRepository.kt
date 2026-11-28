package com.synder.cruise.tenancy.repository

import com.synder.cruise.tenancy.domain.OrgInvitationProject
import java.util.UUID
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param

interface OrgInvitationProjectRepository : JpaRepository<OrgInvitationProject, UUID> {
    /** The projects of every invitation of [invitationIds], with their roles, in one statement however many. */
    @Query("SELECT p FROM OrgInvitationProject p LEFT JOIN FETCH p.roles WHERE p.invitationId IN :invitationIds")
    fun findWithRolesByInvitationIdIn(
        @Param("invitationIds") invitationIds: Collection<UUID>,
    ): List<OrgInvitationProject>
}
