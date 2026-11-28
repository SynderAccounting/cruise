package com.synder.cruise.delivery.domain

import com.synder.cruise.shared.jpa.ProjectScopedEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Table
import java.util.UUID

/**
 * One read-only chat. Attached to a delivery task ([taskId] set) or standalone
 * ([taskId] null). Holds the Claude CLI session id ([cliSessionId], assigned on the first turn) so
 * later turns resume the same conversation context; our [ChatMessage] rows are the display
 * source of truth.
 */
@Entity
@Table(name = "chats")
class Chat(
    /**
     * Mutable so a standalone chat can be adopted by the task it spawned (Approve → "Create task").
     * Unique in the DB — one chat per task — so it is only ever set on a chat that has none.
     */
    @Column(name = "task_id")
    var taskId: UUID? = null,
    @Column(nullable = false, columnDefinition = "text")
    var title: String,
    /** CSV of repos the agent may read; snapshot of the task's targets for a task chat. */
    @Column(name = "repo_targets", nullable = false, columnDefinition = "text")
    var repoTargets: String,
    /** The repo whose main clone is the agent's cwd — must stay stable so `--resume` keeps its session. */
    @Column(name = "primary_repo", nullable = false, length = 100)
    var primaryRepo: String,
    @Column(name = "cli_session_id")
    var cliSessionId: UUID? = null,
    @Enumerated(EnumType.STRING)
    @Column(name = "turn_status", nullable = false, length = 20)
    var turnStatus: ChatTurnStatus = ChatTurnStatus.IDLE,
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    var status: ChatStatus = ChatStatus.ACTIVE,
    /** MANAGER/LEAD/PROJECT_MANAGER-only: when on, a turn gets file-write tools (Edit/Write) instead of the read-only whitelist. */
    @Column(name = "edit_mode", nullable = false)
    var editMode: Boolean = false,
    @Column(name = "created_by", length = 200)
    val createdBy: String? = null,
    /**
     * The engine the chat was started on — an engine's id, "anthropic" — as its starter picked it. Null: Claude, as every
     * chat ran before a chat's engine could be picked.
     */
    @Column(length = 30)
    val engine: String? = null,
    /** The model the chat was started on, as its starter picked it from the names offered. Null: the one the CLI takes by itself. */
    @Column(length = 100)
    val model: String? = null,
) : ProjectScopedEntity()
