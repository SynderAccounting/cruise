package com.synder.cruise.delivery.repository

import com.synder.cruise.delivery.domain.LinkProvider
import com.synder.cruise.delivery.domain.TaskLinkRejection
import java.util.UUID
import org.springframework.data.jpa.repository.JpaRepository

interface TaskLinkRejectionRepository : JpaRepository<TaskLinkRejection, UUID> {
    fun existsByTaskIdAndProviderAndExternalId(
        taskId: UUID,
        provider: LinkProvider,
        externalId: String,
    ): Boolean

    fun deleteByTaskIdAndProviderAndExternalId(
        taskId: UUID,
        provider: LinkProvider,
        externalId: String,
    )
}
