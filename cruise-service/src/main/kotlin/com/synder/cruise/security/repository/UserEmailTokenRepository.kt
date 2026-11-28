package com.synder.cruise.security.repository

import com.synder.cruise.security.domain.EmailTokenPurpose
import com.synder.cruise.security.domain.UserEmailToken
import java.time.Instant
import java.util.UUID
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param

interface UserEmailTokenRepository : JpaRepository<UserEmailToken, UUID> {
    fun findByTokenHash(tokenHash: String): UserEmailToken?

    /** Spends token [id] at [at] unless it is spent already: 1 for the one call that spent it, 0 for any other. */
    @Modifying
    @Query("UPDATE UserEmailToken t SET t.usedAt = :at, t.updatedAt = :at WHERE t.id = :id AND t.usedAt IS NULL")
    fun spend(
        @Param("id") id: UUID,
        @Param("at") at: Instant,
    ): Int

    /** Spends every token of [purpose] of [userId] not spent yet; answers how many. */
    @Modifying
    @Query(
        "UPDATE UserEmailToken t SET t.usedAt = :at, t.updatedAt = :at " +
            "WHERE t.userId = :userId AND t.purpose = :purpose AND t.usedAt IS NULL",
    )
    fun spendOpen(
        @Param("userId") userId: UUID,
        @Param("purpose") purpose: EmailTokenPurpose,
        @Param("at") at: Instant,
    ): Int

    /** Deletes every token that expired before [before]; answers how many. */
    @Modifying
    @Query("DELETE FROM UserEmailToken t WHERE t.expiresAt < :before")
    fun deleteExpiredBefore(
        @Param("before") before: Instant,
    ): Int
}
