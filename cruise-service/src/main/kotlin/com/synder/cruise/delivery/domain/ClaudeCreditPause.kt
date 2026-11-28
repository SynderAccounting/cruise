package com.synder.cruise.delivery.domain

import com.synder.cruise.shared.jpa.BaseEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Table
import java.time.Instant
import java.util.UUID
import org.hibernate.annotations.DynamicUpdate

/**
 * A pause of a Claude credential — a subscription whose credit ran out or whose token the API refused, or,
 * an API key whose credit ran out, that the API refused, or whose rate limit the CLI stopped retrying
 * ([kind]): while it is open ([isOpenAt]:
 * not resumed, and its [resumeAt] not reached) no project of [orgId] whose Claude runs sign in with the credential
 * [tokenFingerprint] names starts a Claude session. Kept once it ends, as its history. The organization's, not a project's:
 * it is read by the credential across the organization's projects, so it carries no tenant ([projectId] only says that the
 * credential paused was that project's own).
 */
@Entity
@Table(name = "claude_credit_pauses")
@DynamicUpdate
class ClaudeCreditPause(
    @Column(name = "org_id", nullable = false, updatable = false)
    val orgId: UUID,
    /** The project whose own token ran out; null for the organization's. */
    @Column(name = "project_id", updatable = false)
    val projectId: UUID? = null,
    /**
     * The credential's fingerprint ([com.synder.cruise.delivery.engine.ClaudeCredential.fingerprint]) — a token's or an
     * API key's — never the credential.
     */
    @Column(name = "token_fingerprint", nullable = false, updatable = false, length = 64)
    val tokenFingerprint: String,
    /** Why it pauses: a subscription's limit — or its refused token, or what befell an API key. */
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false, length = 16)
    val kind: ClaudePauseKind = ClaudePauseKind.USAGE_LIMIT,
    @Column(name = "paused_at", nullable = false, updatable = false)
    val pausedAt: Instant = Instant.now(),
    /**
     * When it ends by itself (auto-resume): the time the CLI said its limit resets, or the server's retry minutes after it
     * began ([com.synder.cruise.delivery.engine.ClaudeCreditPauses.resumeAt]); null: only a manager's resume ends it.
     */
    @Column(name = "resume_at", updatable = false)
    val resumeAt: Instant? = null,
    /** What the CLI said when the credit ran out, the key was refused or its rate limit held. */
    @Column(length = 500, updatable = false)
    val reason: String? = null,
    /** The task whose session found it out, if a task's session did; history, no foreign key. */
    @Column(name = "detected_task_id", updatable = false)
    val detectedTaskId: UUID? = null,
    @Column(name = "resumed_at")
    var resumedAt: Instant? = null,
    /** The manager who resumed it; null while it is open, once their account is gone, or when it ended by itself. */
    @Column(name = "resumed_by")
    var resumedBy: UUID? = null,
) : BaseEntity() {
    /** Whether it holds its projects' Claude runs at [now]: nobody resumed it, and its [resumeAt] — if it has one — is still to come. */
    fun isOpenAt(now: Instant): Boolean = resumedAt == null && resumeAt.let { it == null || it.isAfter(now) }

    /**
     * Whether it ended by itself — at its [resumeAt], by nobody — rather than by a manager's resume or a new token, which
     * can only come before that moment.
     */
    fun endedByItself(): Boolean {
        val ended = resumedAt ?: return false
        val moment = resumeAt ?: return false
        return resumedBy == null && !ended.isBefore(moment)
    }
}
