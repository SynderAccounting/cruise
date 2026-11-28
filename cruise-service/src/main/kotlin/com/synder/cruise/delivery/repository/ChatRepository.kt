package com.synder.cruise.delivery.repository

import com.synder.cruise.delivery.domain.Chat
import java.util.UUID
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param

interface ChatRepository : JpaRepository<Chat, UUID> {
    /** The single chat for a task (one chat per feature); null if none created yet. */
    fun findByTaskId(taskId: UUID): Chat?

    /** All chats, newest-activity first — the global /chat list. */
    fun findAllByOrderByUpdatedAtDesc(): List<Chat>

    /**
     * How many of chats [ids] are project [projectId]'s — of the chats whose turn is running now, the ones that project's
     * deletion waits for. Native SQL, which no tenant filters, as [DeliveryTaskRepository.countRunningInProject].
     */
    @Query(value = "SELECT count(*) FROM chats WHERE project_id = :projectId AND id IN (:ids)", nativeQuery = true)
    fun countInProject(
        @Param("projectId") projectId: UUID,
        @Param("ids") ids: Collection<UUID>,
    ): Long
}
