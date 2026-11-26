package com.synder.cruise.security.repository

import com.synder.cruise.security.domain.Role
import java.util.UUID
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param

interface RoleRepository : JpaRepository<Role, UUID> {
    fun findByName(name: String): Role?

    /**
     * Locks role [name]'s row until the transaction ends and answers its id; null when no such role. The platform admin
     * panel's changes that could leave no enabled platform ADMIN — removing the role, disabling or deleting an account — take
     * the ADMIN row's lock before they count: two at once take turns, and the second counts what the first left.
     * `FOR NO KEY UPDATE`, which a `user_roles` row naming the role does not wait for. Must run inside a transaction.
     */
    @Query(value = "SELECT id FROM roles WHERE name = :name FOR NO KEY UPDATE", nativeQuery = true)
    fun lockByName(
        @Param("name") name: String,
    ): UUID?
}
