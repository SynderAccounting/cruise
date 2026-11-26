package com.synder.cruise.security.repository

import com.synder.cruise.security.domain.SignInProvider
import com.synder.cruise.security.domain.UserIdentity
import java.util.UUID
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import org.springframework.transaction.annotation.Transactional

interface UserIdentityRepository : JpaRepository<UserIdentity, UUID> {
    /** The link of the service account [subject] of [provider]; null when no Cruise account has it. */
    fun findByProviderAndSubject(
        provider: SignInProvider,
        subject: String,
    ): UserIdentity?

    /** Account [userId]'s link to [provider]; null when it has none. */
    fun findByUserIdAndProvider(
        userId: UUID,
        provider: SignInProvider,
    ): UserIdentity?

    fun findByUserId(userId: UUID): List<UserIdentity>

    /** The links of the accounts [userIds], for a page of people: one statement. */
    fun findByUserIdIn(userIds: Collection<UUID>): List<UserIdentity>

    /** Removes account [userId]'s links to [providers]; answers how many there were. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Transactional
    @Query("DELETE FROM UserIdentity i WHERE i.userId = :userId AND i.provider IN :providers")
    fun deleteLinks(
        @Param("userId") userId: UUID,
        @Param("providers") providers: Collection<SignInProvider>,
    ): Int
}
