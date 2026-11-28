package com.synder.cruise.delivery.repository

import com.synder.cruise.delivery.domain.LinkProvider
import com.synder.cruise.delivery.domain.LinkState
import com.synder.cruise.delivery.domain.TaskLink
import java.time.Instant
import java.util.UUID
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import org.springframework.transaction.annotation.Transactional

interface TaskLinkRepository : JpaRepository<TaskLink, UUID> {
    fun findByTaskIdOrderByCreatedAtAsc(taskId: UUID): List<TaskLink>

    fun findByTaskIdIn(taskIds: Collection<UUID>): List<TaskLink>

    fun findByProviderAndExternalId(
        provider: LinkProvider,
        externalId: String,
    ): TaskLink?

    fun findByTaskIdAndPrimaryTrue(taskId: UUID): TaskLink?

    fun existsByProvider(provider: LinkProvider): Boolean

    /** What a link's item was when last read — written alone, so a link changed meanwhile keeps everything else. */
    @Modifying
    @Transactional
    @Query("update TaskLink l set l.state = :state, l.stateCheckedAt = :at where l.id = :id")
    fun updateState(
        @Param("id") id: UUID,
        @Param("state") state: LinkState,
        @Param("at") at: Instant,
    ): Int
}
