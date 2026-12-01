package com.synder.cruise.delivery.repository

import com.synder.cruise.delivery.domain.Chat
import com.synder.cruise.delivery.domain.ChatTurnStatus
import java.time.Instant
import java.util.UUID
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import org.springframework.transaction.annotation.Transactional

/**
 * The chats. A chat is saved whole only when it is made; every write after that is one statement on the columns it is about.
 * Those statements flush the persistence context before they run and clear it after: inside a caller's transaction, a chat it
 * loaded before would otherwise be read back as it was, or flushed whole at commit over what the statement wrote.
 */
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

    /**
     * The current project's chats whose turn is [status] and that were last written before [before]: with RUNNING and the
     * moment this run began, the turns a restart cut off, as a turn this run claims is written after it.
     */
    @Query("SELECT c.id FROM Chat c WHERE c.turnStatus = :status AND c.updatedAt < :before")
    fun findIdsByTurnStatusAndUpdatedAtBefore(
        @Param("status") status: ChatTurnStatus,
        @Param("before") before: Instant,
    ): List<UUID>

    /**
     * Claims chat [id]'s turn: RUNNING as of [at], unless a turn of it is RUNNING already. One statement, so of two messages
     * sent at once only one claims the turn: the other's update waits for the first one's row, then finds the turn RUNNING.
     * Answers 1 when this call claimed the turn, 0 when another turn holds it or the chat is gone. Native SQL, which no tenant
     * filters: [id] comes from a filtered read.
     */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Transactional
    @Query(
        value = "UPDATE chats SET turn_status = 'RUNNING', updated_at = :at WHERE id = :id AND turn_status <> 'RUNNING'",
        nativeQuery = true,
    )
    fun claimTurn(
        @Param("id") id: UUID,
        @Param("at") at: Instant,
    ): Int

    /**
     * Ends chat [id]'s turn as FAILED, as of [at], while it is RUNNING: one statement, so a turn that ended meanwhile keeps
     * the status its end gave it. Answers 1 when it failed the turn, 0 when none was running or the chat is gone. Native
     * SQL, which no tenant filters: [id] comes from a filtered read.
     */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Transactional
    @Query(
        value = "UPDATE chats SET turn_status = 'FAILED', updated_at = :at WHERE id = :id AND turn_status = 'RUNNING'",
        nativeQuery = true,
    )
    fun failTurn(
        @Param("id") id: UUID,
        @Param("at") at: Instant,
    ): Int

    /**
     * Ends chat [id]'s turn as IDLE, answered, as of [at], while it is RUNNING: one statement on the turn alone, so whatever
     * else changed on the chat while the turn ran stands, and a turn settled meanwhile keeps the status that settled it.
     * Answers 1 when it ended the turn, 0 when none was running or the chat is gone. Native SQL, which no tenant filters:
     * [id] comes from a filtered read.
     */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Transactional
    @Query(
        value = "UPDATE chats SET turn_status = 'IDLE', updated_at = :at WHERE id = :id AND turn_status = 'RUNNING'",
        nativeQuery = true,
    )
    fun endTurn(
        @Param("id") id: UUID,
        @Param("at") at: Instant,
    ): Int

    /**
     * Makes standalone chat [id] task [taskId]'s chat, titled [title], as of [at], while it belongs to no task: the task and
     * the title alone, so the turn and the edit mode stay as whatever wrote them last left them. Answers 1 when it linked the
     * chat, 0 when the chat belongs to a task already or is gone. A task that has a chat of its own already is refused by the
     * unique index on `task_id`. Native SQL, which no tenant filters: [id] comes from a filtered read.
     */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Transactional
    @Query(
        value = "UPDATE chats SET task_id = :taskId, title = :title, updated_at = :at WHERE id = :id AND task_id IS NULL",
        nativeQuery = true,
    )
    fun adoptIntoTask(
        @Param("id") id: UUID,
        @Param("taskId") taskId: UUID,
        @Param("title") title: String,
        @Param("at") at: Instant,
    ): Int

    /**
     * Switches chat [id]'s edit mode to [editMode], as of [at], and drops its CLI session, so the next turn starts a fresh one
     * that is told the new mode — when the chat is not in that mode already. The mode and the session alone: a turn claimed
     * or ended meanwhile stays as it was left. Answers 1 when it switched, 0 when the chat was in [editMode] already or is
     * gone. Native SQL, which no tenant filters: [id] comes from a filtered read.
     */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Transactional
    @Query(
        value = "UPDATE chats SET edit_mode = :editMode, cli_session_id = NULL, updated_at = :at WHERE id = :id AND edit_mode <> :editMode",
        nativeQuery = true,
    )
    fun switchEditMode(
        @Param("id") id: UUID,
        @Param("editMode") editMode: Boolean,
        @Param("at") at: Instant,
    ): Int

    /**
     * Keeps [sessionId] as chat [id]'s CLI session, the one its next turns resume, as of [at] — while the chat is still in
     * [editMode], the mode the session was started in: a switch of edit mode since dropped the session, and that stands. The
     * session alone is written. Answers 1 when it kept the session, 0 when the chat's mode changed or the chat is gone.
     * Native SQL, which no tenant filters: [id] comes from a filtered read.
     */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Transactional
    @Query(
        value = "UPDATE chats SET cli_session_id = :sessionId, updated_at = :at WHERE id = :id AND edit_mode = :editMode",
        nativeQuery = true,
    )
    fun keepSession(
        @Param("id") id: UUID,
        @Param("sessionId") sessionId: UUID,
        @Param("editMode") editMode: Boolean,
        @Param("at") at: Instant,
    ): Int
}
