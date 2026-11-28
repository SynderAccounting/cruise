package com.synder.cruise.delivery.repository

import com.synder.cruise.delivery.domain.ClaudeCreditPause
import com.synder.cruise.delivery.domain.ClaudePauseKind
import java.time.Instant
import java.util.UUID
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional

interface ClaudeCreditPauseRepository : JpaRepository<ClaudeCreditPause, UUID> {
    /**
     * The pause of the token [fingerprint] names in organization [orgId] that is not marked ended — at most one
     * (uq_claude_credit_pauses_open). One past its `resume_at` is over all the same ([ClaudeCreditPause.isOpenAt]).
     */
    fun findFirstByOrgIdAndTokenFingerprintAndResumedAtIsNull(
        orgId: UUID,
        fingerprint: String,
    ): ClaudeCreditPause?

    /**
     * The latest pause of [kind] of the credential [fingerprint] names in organization [orgId] that has ended — what a new
     * pause of that kind backs off from when that one ended by itself
     * ([com.synder.cruise.delivery.engine.ClaudeCreditPauses.record]).
     */
    fun findFirstByOrgIdAndTokenFingerprintAndKindAndResumedAtIsNotNullOrderByResumedAtDesc(
        orgId: UUID,
        fingerprint: String,
        kind: ClaudePauseKind,
    ): ClaudeCreditPause?

    /**
     * Marks pause [id], whose `resume_at` has passed by [now], ended by itself: resumed at that moment, by nobody. One
     * statement, so a manager's resume of it in between is not written over. Answers 1, or 0 when it had ended already. In
     * a transaction of its own: a failure here never marks the caller's rollback-only, and its rollback never takes this.
     */
    @Modifying
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    @Query(
        value =
            "UPDATE claude_credit_pauses SET resumed_at = resume_at, updated_at = :now " +
                "WHERE id = :id AND resumed_at IS NULL AND resume_at <= :now",
        nativeQuery = true,
    )
    fun endByItself(
        @Param("id") id: UUID,
        @Param("now") now: Instant,
    ): Int
}
