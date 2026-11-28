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
 * One service's account linked to one Cruise account: the service, its own id of the person ([subject]) and what
 * it calls them ([name] — shown, never trusted). A GitHub or Atlassian sign-in finds its account by ([provider], [subject]);
 * Google's sign-in goes by the address it vouches for and only records its row.
 */
@Entity
@Table(name = "user_identities")
class UserIdentity(
    @Column(name = "user_id", nullable = false)
    var userId: UUID,
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    val provider: SignInProvider,
    @Column(nullable = false, length = 255)
    var subject: String,
    @Column(length = 255)
    var name: String? = null,
    @Column(name = "linked_at", nullable = false)
    var linkedAt: Instant = Instant.now(),
    @Column(name = "last_used_at")
    var lastUsedAt: Instant? = null,
) : BaseEntity()
