package com.synder.cruise.security.domain

import com.synder.cruise.shared.jpa.BaseEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.EnumType
import jakarta.persistence.Enumerated
import jakarta.persistence.Table
import java.time.Instant
import java.util.UUID

/**
 * The token of one mailed link: whose account, what for, where it was sent and until when. The token itself is
 * never stored — only [tokenHash], the SHA-256 of its 32 random bytes in hex — so a copy of the table opens no link. Spent
 * once ([usedAt]); the daily sweep deletes it a week after it expired. Not a project's data: no tenant filters it.
 */
@Entity
@Table(name = "user_email_tokens")
class UserEmailToken(
    @Column(name = "user_id", nullable = false, updatable = false)
    val userId: UUID,
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false, length = 20)
    val purpose: EmailTokenPurpose,
    @Column(name = "token_hash", nullable = false, updatable = false, length = 64)
    val tokenHash: String,
    /** The address the link was sent to. */
    @Column(nullable = false, updatable = false, length = 255)
    val email: String,
    @Column(name = "expires_at", nullable = false, updatable = false)
    val expiresAt: Instant,
    @Column(name = "used_at")
    var usedAt: Instant? = null,
) : BaseEntity()
